import { Ionicons } from '@expo/vector-icons';
import { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, ScrollView, Text, TextInput, View } from 'react-native';
import * as Haptics from '../haptics';
import { changePassword, confirmEmailChange, friendlyError, refreshAccountEmail, requestEmailChange, sendReauthCode } from '../sync';
import { font, radius, space, type, useTheme } from '../theme';
import { Press } from './Press';
import { Sheet } from './Sheet';

export type AccountEditMode = 'password' | 'email';

type Step = 'start' | 'code' | 'done';

const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;

/**
 * "Cambiar contraseña" and "Cambiar correo" from Configuración (1.13).
 *
 * Password: a 6-digit code to your email proves it's you, so you don't need to
 * remember the old password (Supabase reauthentication + nonce).
 * Email: Supabase sends one code to the current address and one to the new;
 * the change happens when both are confirmed (secure email change). Each code
 * is checked on its own, so a typo in one doesn't make you redo the other.
 */
export function AccountEditSheet({
  mode,
  email,
  onClose,
  onEmailChanged,
}: {
  mode: AccountEditMode | null;
  email: string | null;
  onClose: () => void;
  onEmailChanged: (email: string) => void;
}) {
  const { c } = useTheme();
  const visible = mode !== null;
  const [shown, setShown] = useState<AccountEditMode>('password');
  const [step, setStep] = useState<Step>('start');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const [code, setCode] = useState('');
  const [password, setPassword] = useState('');
  const [showPw, setShowPw] = useState(false);

  const [newEmail, setNewEmail] = useState('');
  const [codeOld, setCodeOld] = useState('');
  const [codeNew, setCodeNew] = useState('');
  const [okOld, setOkOld] = useState(false);
  const [okNew, setOkNew] = useState(false);
  const [finalEmail, setFinalEmail] = useState('');
  const passwordRef = useRef<TextInput>(null);
  const codeNewRef = useRef<TextInput>(null);

  useEffect(() => {
    if (!mode) return;
    setShown(mode);
    setStep('start');
    setBusy(false);
    setError(null);
    setNotice(null);
    setCode('');
    setPassword('');
    setShowPw(false);
    setNewEmail('');
    setCodeOld('');
    setCodeNew('');
    setOkOld(false);
    setOkNew(false);
    setFinalEmail('');
  }, [mode]);

  const fail = (e: unknown) => {
    Haptics.notificationAsync(Haptics.NotificationFeedbackType.Error).catch(() => {});
    const msg = e instanceof Error ? e.message : String(e);
    // In this sheet "already registered" means the new address belongs to another account.
    setError(/already registered|already exists|already been registered/i.test(msg) ? 'Ese correo ya lo usa otra cuenta de MRitmo.' : friendlyError(e));
  };

  const run = async (work: () => Promise<void>) => {
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      await work();
    } catch (e) {
      fail(e);
    } finally {
      setBusy(false);
    }
  };

  const digits = (t: string) => t.replace(/\D/g, '').slice(0, 6);
  const target = newEmail.trim().toLowerCase();

  /* ─── Password ─── */

  const sendCode = (again = false) =>
    run(async () => {
      await sendReauthCode();
      setNotice(again ? `Listo, te enviamos otro código a ${email}. Usa el más reciente.` : null);
      setStep('code');
    });

  const savePassword = () =>
    run(async () => {
      await changePassword(password, code);
      Haptics.notificationAsync(Haptics.NotificationFeedbackType.Success).catch(() => {});
      setStep('done');
    });

  /* ─── Email ─── */

  const sendEmailCodes = (again = false) =>
    run(async () => {
      if (!EMAIL_RE.test(target)) throw new Error('invalid email');
      if (target === (email ?? '').toLowerCase()) throw new Error('same email');
      await requestEmailChange(target);
      setOkOld(false);
      setOkNew(false);
      setCodeOld('');
      setCodeNew('');
      setNotice(again ? 'Listo, enviamos códigos nuevos. Usa los de los correos más recientes.' : null);
      setStep('code');
    });

  const confirmEmail = () =>
    run(async () => {
      let oldDone = okOld;
      let newDone = okNew;
      if (!oldDone && codeOld.length === 6 && email) {
        await confirmEmailChange(email, codeOld);
        oldDone = true;
        setOkOld(true);
      }
      if (!newDone && codeNew.length === 6) {
        await confirmEmailChange(target, codeNew);
        newDone = true;
        setOkNew(true);
      }
      if (oldDone && newDone) {
        const now = (await refreshAccountEmail()) ?? target;
        setFinalEmail(now);
        onEmailChanged(now);
        Haptics.notificationAsync(Haptics.NotificationFeedbackType.Success).catch(() => {});
        setStep('done');
      }
    });

  /* ─── UI pieces ─── */

  const input = {
    fontFamily: font.regular,
    fontSize: 17,
    letterSpacing: -0.2,
    color: c.text,
    backgroundColor: c.surface,
    borderRadius: radius.md,
    paddingHorizontal: space.lg,
    paddingVertical: 14,
  } as const;

  const codeInput = (value: string, onChange: (t: string) => void, label: string, opts: { done?: boolean; onSubmit?: () => void; ref?: React.RefObject<TextInput | null> } = {}) => (
    <View>
      <TextInput
        ref={opts.ref}
        value={opts.done ? '✓ Confirmado' : value}
        onChangeText={(t) => {
          onChange(digits(t));
          setError(null);
        }}
        editable={!opts.done && !busy}
        placeholder="000000"
        placeholderTextColor={c.textTertiary}
        keyboardType="number-pad"
        autoComplete="one-time-code"
        textContentType="oneTimeCode"
        maxLength={opts.done ? 20 : 6}
        returnKeyType="next"
        onSubmitEditing={opts.onSubmit}
        selectionColor={c.ink}
        cursorColor={c.ink}
        accessibilityLabel={label}
        style={[
          input,
          opts.done
            ? { fontFamily: font.medium, color: c.textSecondary }
            : { fontFamily: font.semibold, fontSize: 22, letterSpacing: 6, fontVariant: ['tabular-nums'] },
        ]}
      />
    </View>
  );

  const label = (text: string) => <Text style={[type.callout, { color: c.text, marginTop: space.lg, marginBottom: space.sm }]}>{text}</Text>;

  const primary = (text: string, onPress: () => void, enabled: boolean) => (
    <Press
      onPress={onPress}
      disabled={!enabled || busy}
      accessibilityRole="button"
      accessibilityState={{ disabled: !enabled || busy }}
      style={{ marginTop: space.xl, height: 54, borderRadius: radius.pill, backgroundColor: c.ink, opacity: enabled ? 1 : 0.3, alignItems: 'center', justifyContent: 'center' }}
    >
      {busy ? <ActivityIndicator color={c.inkOnInk} /> : <Text style={[type.headline, { color: c.inkOnInk }]}>{text}</Text>}
    </Press>
  );

  const link = (text: string, onPress: () => void) => (
    <Press onPress={onPress} disabled={busy} accessibilityRole="button" style={{ alignSelf: 'center', paddingVertical: space.md, paddingHorizontal: space.lg, marginTop: space.xs }}>
      <Text style={[type.callout, { color: c.textSecondary }]}>{text}</Text>
    </Press>
  );

  const messages = (
    <>
      {error ? <Text style={[type.footnote, { color: c.danger, marginTop: space.md }]}>{error}</Text> : null}
      {notice && !error ? <Text style={[type.footnote, { color: c.textSecondary, marginTop: space.md }]}>{notice}</Text> : null}
    </>
  );

  let body: React.ReactNode;

  if (step === 'done') {
    body = (
      <View>
        <Ionicons name="checkmark-circle-outline" size={34} color={c.text} />
        <Text style={[type.title, { color: c.text, marginTop: space.md }]}>{shown === 'password' ? 'Tu contraseña cambió' : 'Tu correo cambió'}</Text>
        <Text style={[type.body, { color: c.textSecondary, marginTop: space.sm }]}>
          {shown === 'password'
            ? 'Úsala la próxima vez que inicies sesión. En este teléfono sigues con la sesión iniciada.'
            : `Ahora entras con ${finalEmail}. Los correos de MRitmo llegan ahí.`}
        </Text>
        {primary('Listo', onClose, true)}
      </View>
    );
  } else if (shown === 'password') {
    body =
      step === 'start' ? (
        <View>
          <Text style={[type.title, { color: c.text }]}>Cambiar contraseña</Text>
          <Text style={[type.body, { color: c.textSecondary, marginTop: space.sm }]}>
            No necesitas la contraseña actual. Te enviamos un código de 6 dígitos a <Text style={{ color: c.text, fontFamily: font.semibold }}>{email}</Text> para confirmar que eres tú.
          </Text>
          {messages}
          {primary('Enviar código', () => sendCode(false), true)}
        </View>
      ) : (
        <View>
          <Text style={[type.title, { color: c.text }]}>Nueva contraseña</Text>
          <Text style={[type.callout, { color: c.textSecondary, marginTop: space.xs }]}>Revisa {email}. El código vence en 1 hora.</Text>
          {label('Código del correo')}
          {codeInput(code, setCode, 'Código del correo', { onSubmit: () => passwordRef.current?.focus() })}
          {label('Contraseña nueva')}
          <View>
            <TextInput
              ref={passwordRef}
              value={password}
              onChangeText={(t) => {
                setPassword(t);
                setError(null);
              }}
              editable={!busy}
              placeholder="Mínimo 6 caracteres"
              placeholderTextColor={c.textTertiary}
              secureTextEntry={!showPw}
              autoCapitalize="none"
              autoCorrect={false}
              autoComplete="new-password"
              textContentType="newPassword"
              returnKeyType="go"
              onSubmitEditing={() => code.length === 6 && password.length >= 6 && savePassword()}
              selectionColor={c.ink}
              cursorColor={c.ink}
              style={[input, { paddingRight: 52 }]}
            />
            <Press
              onPress={() => setShowPw(!showPw)}
              accessibilityRole="button"
              accessibilityLabel={showPw ? 'Ocultar contraseña' : 'Mostrar contraseña'}
              style={{ position: 'absolute', right: 4, top: 0, bottom: 0, width: 44, alignItems: 'center', justifyContent: 'center' }}
            >
              <Ionicons name={showPw ? 'eye-off-outline' : 'eye-outline'} size={20} color={c.textSecondary} />
            </Press>
          </View>
          {messages}
          {primary('Cambiar contraseña', savePassword, code.length === 6 && password.length >= 6)}
          {link('Reenviar código', () => sendCode(true))}
        </View>
      );
  } else {
    body =
      step === 'start' ? (
        <View>
          <Text style={[type.title, { color: c.text }]}>Cambiar correo</Text>
          <Text style={[type.callout, { color: c.textSecondary, marginTop: space.xs }]}>Ahora: {email}</Text>
          {label('Correo nuevo')}
          <TextInput
            value={newEmail}
            onChangeText={(t) => {
              setNewEmail(t);
              setError(null);
            }}
            editable={!busy}
            placeholder="tu@correo.com"
            placeholderTextColor={c.textTertiary}
            keyboardType="email-address"
            autoCapitalize="none"
            autoCorrect={false}
            autoComplete="email"
            textContentType="emailAddress"
            returnKeyType="go"
            onSubmitEditing={() => EMAIL_RE.test(target) && sendEmailCodes(false)}
            selectionColor={c.ink}
            cursorColor={c.ink}
            style={input}
          />
          <Text style={[type.footnote, { color: c.textSecondary, marginTop: space.md }]}>
            Para proteger tu cuenta te enviamos un código a tu correo actual y otro al nuevo. El cambio se hace cuando confirmas los dos.
          </Text>
          {messages}
          {primary('Enviar códigos', () => sendEmailCodes(false), EMAIL_RE.test(target))}
        </View>
      ) : (
        <View>
          <Text style={[type.title, { color: c.text }]}>Confirma los dos correos</Text>
          <Text style={[type.callout, { color: c.textSecondary, marginTop: space.xs }]}>Los códigos vencen en 1 hora.</Text>
          {label(`Código de ${email}`)}
          {codeInput(codeOld, setCodeOld, `Código de ${email}`, { done: okOld, onSubmit: () => codeNewRef.current?.focus() })}
          {label(`Código de ${target}`)}
          {codeInput(codeNew, setCodeNew, `Código de ${target}`, { done: okNew, ref: codeNewRef, onSubmit: () => confirmEmail() })}
          {messages}
          {primary('Confirmar cambio', confirmEmail, (okOld || codeOld.length === 6) && (okNew || codeNew.length === 6))}
          {link('Reenviar códigos', () => sendEmailCodes(true))}
        </View>
      );
  }

  return (
    <Sheet visible={visible} onClose={busy ? () => {} : onClose}>
      <ScrollView showsVerticalScrollIndicator={false} keyboardShouldPersistTaps="handled" bounces={false}>
        {body}
      </ScrollView>
    </Sheet>
  );
}
