/**
 * Account and backup. Everything you have lives in one row of `user_state`,
 * readable only by you. Sync is pull → merge → push, so it is safe to run
 * any time: on login, on returning to the app, and shortly after any change.
 */
import 'react-native-url-polyfill/auto';
import AsyncStorage from '@react-native-async-storage/async-storage';
import { createClient, Session } from '@supabase/supabase-js';
import { AppState, Platform } from 'react-native';
import { applySyncState, loadMeta, loadSyncState, mergeState, saveMeta, SyncState } from './data';
import { applyInbox } from './inbox';

// Publishable key: designed to ship inside apps. Access is enforced by Row Level Security.
const SUPABASE_URL = 'https://qehkinjwkpfmmmyxqjxm.supabase.co';
const SUPABASE_KEY = 'sb_publishable_NydqYFDOgermKtIMkasdAA_5HZvlGSa';

export const AUTH_REDIRECT = 'ritmo://auth';

export const supabase = createClient(SUPABASE_URL, SUPABASE_KEY, {
  auth: {
    storage: AsyncStorage,
    autoRefreshToken: true,
    persistSession: true,
    detectSessionInUrl: false,
  },
});

// Refresh tokens only while the app is in front, as Supabase recommends for mobile.
if (Platform.OS !== 'web') {
  AppState.addEventListener('change', (state) => {
    if (state === 'active') supabase.auth.startAutoRefresh();
    else supabase.auth.stopAutoRefresh();
  });
}

const MESSAGES: [RegExp, string][] = [
  [/nonce|reauthenticat/i, 'Ese código ya no sirve. Pide uno nuevo.'],
  [/same.*email|email.*same|new email.*current/i, 'Ese ya es tu correo. Escribe uno distinto.'],
  [/invalid login credentials/i, 'Correo o contraseña incorrectos.'],
  [/email not confirmed/i, 'Confirma tu correo con el enlace que te enviamos y vuelve a intentarlo.'],
  [/already registered|already exists/i, 'Ya existe una cuenta con ese correo. Inicia sesión.'],
  [/password should be at least|weak password/i, 'La contraseña debe tener al menos 6 caracteres.'],
  [/invalid email|unable to validate email/i, 'Ese correo no parece válido.'],
  [/rate limit|too many/i, 'Demasiados intentos. Espera un momento y vuelve a intentarlo.'],
  [/network|fetch/i, 'Sin conexión. Revisa tu internet e inténtalo de nuevo.'],
  [/expired|invalid.*(token|otp|code)|(token|otp|code).*invalid/i, 'Ese código o enlace ya no sirve. Pide uno nuevo.'],
  [/should be different|same password/i, 'Usa una contraseña distinta a la anterior.'],
  [/signups not allowed|user not found|otp/i, 'No hay una cuenta con ese correo. Crea una primero.'],
];

export function friendlyError(e: unknown) {
  const msg = e instanceof Error ? e.message : String((e as { message?: string })?.message ?? e);
  return MESSAGES.find(([re]) => re.test(msg))?.[1] ?? 'Algo salió mal. Inténtalo de nuevo.';
}

export async function getSession(): Promise<Session | null> {
  try {
    return (await supabase.auth.getSession()).data.session;
  } catch {
    return null;
  }
}

/**
 * Version of mritmo.com/terminos and mritmo.com/privacidad the person accepts when
 * creating an account. Bump it when either document changes in substance.
 */
export const LEGAL_VERSION = '2026-10-14';

/** Returns 'signed-in' when the account is ready, or 'confirm' when an email confirmation is pending. */
export async function signUp(email: string, password: string): Promise<'signed-in' | 'confirm'> {
  const { data, error } = await supabase.auth.signUp({
    email: email.trim(),
    password,
    options: {
      emailRedirectTo: AUTH_REDIRECT,
      // Proof of the prior, express and informed authorization (Ley 1581 de 2012):
      // what was accepted, which version and when. Stored with the account.
      data: { consent: { terms: LEGAL_VERSION, privacy: LEGAL_VERSION, at: new Date().toISOString(), source: 'app' } },
    },
  });
  if (error) throw error;
  // With email confirmation on, Supabase hides existing accounts behind an empty identities list.
  if (data.user && data.user.identities && data.user.identities.length === 0) {
    throw new Error('User already registered');
  }
  return data.session ? 'signed-in' : 'confirm';
}

export async function signIn(email: string, password: string) {
  const { error } = await supabase.auth.signInWithPassword({ email: email.trim(), password });
  if (error) throw error;
}

/** Passwordless: a one-tap sign-in link sent to the email of an existing account. */
export async function signInWithLink(email: string) {
  const { error } = await supabase.auth.signInWithOtp({
    email: email.trim(),
    options: { emailRedirectTo: AUTH_REDIRECT, shouldCreateUser: false },
  });
  if (error) throw error;
}

export async function resendSignup(email: string) {
  const { error } = await supabase.auth.resend({ type: 'signup', email: email.trim(), options: { emailRedirectTo: AUTH_REDIRECT } });
  if (error) throw error;
}

export async function signOut() {
  await supabase.auth.signOut().catch(() => {});
}

/**
 * Delete the account and everything on the server (1.9). Runs the Edge Function
 * delete-account with your own session: rooms you own pass to their oldest
 * member, the rest goes in cascade. What is on this phone stays until the
 * caller clears it. `confirm` is the word the person typed ("ELIMINAR").
 */
export async function deleteAccount(confirm: string) {
  const session = await getSession();
  if (!session) throw new Error('Inicia sesión primero.');
  const { error } = await supabase.functions.invoke('delete-account', { body: { confirm } });
  if (!error) return;
  // FunctionsHttpError carries the response: show the function's own message when there is one.
  const ctx = (error as { context?: Response }).context;
  let message = '';
  try {
    message = String(((await ctx?.json?.()) as { error?: string } | undefined)?.error ?? '');
  } catch {}
  if (message) throw new Error(message);
  if (/fetch|network|relay|failed to send/i.test(error.message)) throw new Error('Sin conexión. Revisa tu internet e inténtalo de nuevo.');
  throw new Error('No se pudo eliminar la cuenta. Inténtalo de nuevo en un momento.');
}

/** After the account is gone: drop the local session without calling the server. */
export async function forgetSession() {
  await supabase.auth.signOut({ scope: 'local' }).catch(() => {});
}

export async function resetPassword(email: string) {
  const { error } = await supabase.auth.resetPasswordForEmail(email.trim(), { redirectTo: AUTH_REDIRECT });
  if (error) throw error;
}

const EMAIL_CODE_KEY = 'ritmo.emailcode.v1';

/**
 * Do account emails carry the 6-digit code? Only with our own SMTP and
 * templates (the server flow sets app_flags.email_code). Supabase's default
 * mailer sends just the link, so until then the app doesn't ask for a code.
 * Cached, so the answer is instant and survives having no connection.
 */
export async function emailHasCode(): Promise<boolean> {
  const cached = await AsyncStorage.getItem(EMAIL_CODE_KEY).catch(() => null);
  try {
    const { data, error } = await supabase.from('app_flags').select('value').eq('key', 'email_code').maybeSingle();
    if (error) throw error;
    const on = data?.value === true;
    AsyncStorage.setItem(EMAIL_CODE_KEY, on ? '1' : '0').catch(() => {});
    return on;
  } catch {
    return cached === '1';
  }
}

export async function emailHasCodeCached(): Promise<boolean> {
  return (await AsyncStorage.getItem(EMAIL_CODE_KEY).catch(() => null)) === '1';
}

export type EmailCodeKind = 'signup' | 'link' | 'recovery';

/**
 * The 6-digit code from any account email. Same result as tapping the link,
 * for when the link opens in a browser instead of in MRitmo.
 */
export async function verifyEmailCode(email: string, code: string, kind: EmailCodeKind) {
  const type = kind === 'recovery' ? 'recovery' : kind === 'signup' ? 'signup' : 'email';
  const { error } = await supabase.auth.verifyOtp({ email: email.trim(), token: code.trim(), type });
  if (error) throw error;
}

/* ─── Change email or password from Configuración (1.13) ─────────────────── */

/** Sends a 6-digit code to the account's email: proof that it's you, no old password needed. */
export async function sendReauthCode() {
  const { error } = await supabase.auth.reauthenticate();
  if (error) throw error;
}

/** New password, confirmed with the code from sendReauthCode (the "nonce"). */
export async function changePassword(password: string, code: string) {
  const { error } = await supabase.auth.updateUser({ password, nonce: code.trim() });
  if (error) throw error;
}

/**
 * Starts the email change. With secure email change (set by the server flow),
 * Supabase sends a code to the current address and another to the new one;
 * the change happens once both are confirmed.
 */
export async function requestEmailChange(newEmail: string) {
  const { error } = await supabase.auth.updateUser({ email: newEmail.trim().toLowerCase() }, { emailRedirectTo: AUTH_REDIRECT });
  if (error) throw error;
}

/** Confirms one of the two email-change codes (current or new address). */
export async function confirmEmailChange(email: string, code: string) {
  const { error } = await supabase.auth.verifyOtp({ email: email.trim().toLowerCase(), token: code.trim(), type: 'email_change' });
  if (error) throw error;
}

/** The address the account has right now, straight from the server (after a change). */
export async function refreshAccountEmail(): Promise<string | null> {
  await supabase.auth.refreshSession().catch(() => null);
  const { data } = await supabase.auth.getUser();
  return data.user?.email ?? null;
}

export async function updatePassword(password: string) {
  const { error } = await supabase.auth.updateUser({ password });
  if (error) throw error;
}

export type AuthUrlResult = { ok: true; recovery: boolean } | { ok: false; message: string } | null;

/**
 * Finish a link from an account email: ritmo://auth#access_token=…&refresh_token=…&type=…
 * `recovery` means "Olvidé mi contraseña": the app then asks for the new one.
 */
export async function handleAuthUrl(url: string): Promise<AuthUrlResult> {
  if (!url.startsWith(AUTH_REDIRECT)) return null;
  const params = new URLSearchParams([url.split('#')[1], url.split('?')[1]?.split('#')[0]].filter(Boolean).join('&'));
  const err = params.get('error_description') || params.get('error');
  if (err) return { ok: false, message: friendlyError(new Error(err.replace(/\+/g, ' '))) };
  const access_token = params.get('access_token');
  const refresh_token = params.get('refresh_token');
  if (!access_token || !refresh_token) return null;
  const { error } = await supabase.auth.setSession({ access_token, refresh_token });
  if (error) return { ok: false, message: friendlyError(error) };
  return { ok: true, recovery: params.get('type') === 'recovery' };
}

let inFlight: Promise<SyncResult> | null = null;

export type SyncResult = { ok: true; state: SyncState; changedLocal: boolean } | { ok: false; reason: 'signed-out' | 'error'; message?: string };

/** Pull the backup, merge with what is on this phone, save both. Serialized. */
export function syncNow(): Promise<SyncResult> {
  if (inFlight) return inFlight;
  inFlight = (async (): Promise<SyncResult> => {
    try {
      const session = await getSession();
      if (!session) return { ok: false, reason: 'signed-out' };
      const userId = session.user.id;

      // 1.10: first apply what Claude left in the inbox, as if you had done it here.
      const fromClaude = await applyInbox(supabase, userId);

      const local = await loadSyncState();
      const { data: row, error } = await supabase.from('user_state').select('data').eq('user_id', userId).maybeSingle();
      if (error) throw error;

      const remote = (row?.data ?? null) as SyncState | null;
      const merged = remote ? mergeState(local, { ...remote, updatedAt: remote.updatedAt ?? 0 }) : local;
      const changedLocal =
        fromClaude > 0 || JSON.stringify([merged.tasks, merged.habits, merged.settings]) !== JSON.stringify([local.tasks, local.habits, local.settings]);

      // If you edited something while we waited on the network, keep your edit
      // and merge again on the next pass instead of overwriting it.
      const metaNow = await loadMeta();
      if (metaNow.updatedAt !== local.updatedAt) {
        scheduleSync(undefined, 1500);
        return { ok: true, state: local, changedLocal: fromClaude > 0 };
      }

      if (changedLocal) await applySyncState(merged);
      else await saveMeta({ ...metaNow, lastSync: Date.now() });

      const { error: upErr } = await supabase
        .from('user_state')
        .upsert({ user_id: userId, data: merged, updated_at: new Date().toISOString() });
      if (upErr) throw upErr;

      return { ok: true, state: merged, changedLocal };
    } catch (e) {
      return { ok: false, reason: 'error', message: friendlyError(e) };
    } finally {
      inFlight = null;
    }
  })();
  return inFlight;
}

let pushTimer: ReturnType<typeof setTimeout> | null = null;

/** Back up a few seconds after the last change. */
export function scheduleSync(onDone?: (r: SyncResult) => void, delay = 3000) {
  if (pushTimer) clearTimeout(pushTimer);
  pushTimer = setTimeout(() => {
    pushTimer = null;
    syncNow().then((r) => onDone?.(r));
  }, delay);
}
