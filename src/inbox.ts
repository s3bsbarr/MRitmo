/**
 * 1.10 · Órdenes de Claude.
 *
 * Desde un chat, Claude no toca el respaldo (user_state): deja órdenes en
 * `ritmo_inbox` (ver supabase/migrations/20261213000100_ritmo_1_10_claude.sql).
 * Aquí el celular las aplica sobre lo que tiene guardado, como si las hubieras
 * hecho tú, y las marca como aplicadas. Corre al sincronizar: al abrir la app,
 * en vivo con la app abierta y cuando llega el push con la app cerrada.
 *
 * Aplicar dos veces la misma orden no duplica nada: las tareas nuevas traen su
 * id (o se deriva del id de la orden) y el resto de órdenes son por id.
 */
import type { SupabaseClient } from '@supabase/supabase-js';
import { atTime, completeTask, dayKey, Habit, loadHabits, loadTasks, rememberDeleted, saveHabits, saveTasks, Task } from './data';

type Op = 'add_task' | 'update_task' | 'done_task' | 'delete_task' | 'add_habit' | 'delete_habit';
type Row = { id: number; op: Op; item: Record<string, unknown> | null };

const str = (v: unknown) => (typeof v === 'string' ? v.trim() : '');
const isDay = (v: unknown): v is string => typeof v === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(v);
const isTime = (v: unknown): v is string => typeof v === 'string' && /^\d{1,2}:\d{2}$/.test(v);
const minutesOf = (v: unknown, fallback: number) => {
  const n = Math.round(Number(v));
  return Number.isFinite(n) && n > 0 ? Math.min(n, 24 * 60) : fallback;
};

/** Applies one order to the lists. Returns a short result for the server log. */
function applyOne(row: Row, tasks: Task[], habits: Habit[], deleted: string[], now: number): { tasks: Task[]; habits: Habit[]; result: string } {
  const it = row.item ?? {};
  const id = str(it.id);
  switch (row.op) {
    case 'add_task': {
      const title = str(it.title).slice(0, 120);
      if (!title) return { tasks, habits, result: 'sin título' };
      const tid = id || `claude${row.id}`;
      if (tasks.some((t) => t.id === tid)) return { tasks, habits, result: 'ya existía' };
      const day = isDay(it.day) ? it.day : dayKey(new Date(now));
      const task: Task = { id: tid, title, minutes: minutesOf(it.minutes, 30), day, done: false, createdAt: now };
      if (isTime(it.time)) task.at = atTime(day, it.time);
      return { tasks: [...tasks, task], habits, result: 'ok' };
    }
    case 'update_task': {
      if (!tasks.some((t) => t.id === id)) return { tasks, habits, result: 'no existe' };
      return {
        tasks: tasks.map((t) => {
          if (t.id !== id) return t;
          const next: Task = { ...t };
          const title = str(it.title).slice(0, 120);
          if (title) next.title = title;
          if (it.minutes !== undefined) next.minutes = minutesOf(it.minutes, t.minutes);
          if (isDay(it.day)) next.day = it.day;
          if ('time' in it) {
            if (isTime(it.time)) next.at = atTime(next.day, it.time);
            else delete next.at;
          } else if (isDay(it.day) && t.at) {
            // Moving a scheduled task to another day keeps its hour.
            const d = new Date(t.at);
            next.at = atTime(next.day, `${d.getHours()}:${d.getMinutes()}`);
          }
          return next;
        }),
        habits,
        result: 'ok',
      };
    }
    case 'done_task':
      if (!tasks.some((t) => t.id === id)) return { tasks, habits, result: 'no existe' };
      return { tasks: completeTask(tasks, id, now), habits, result: 'ok' };
    case 'delete_task':
      if (!tasks.some((t) => t.id === id)) return { tasks, habits, result: 'no existe' };
      deleted.push(id);
      return { tasks: tasks.filter((t) => t.id !== id), habits, result: 'ok' };
    case 'add_habit': {
      const title = str(it.title).slice(0, 60);
      if (!title) return { tasks, habits, result: 'sin título' };
      const hid = id || `claude${row.id}`;
      if (habits.some((h) => h.id === hid)) return { tasks, habits, result: 'ya existía' };
      const habit: Habit = { id: hid, title, createdAt: now, checks: [] };
      if (isTime(it.time)) habit.time = it.time;
      return { tasks, habits: [...habits, habit], result: 'ok' };
    }
    case 'delete_habit':
      if (!habits.some((h) => h.id === id)) return { tasks, habits, result: 'no existe' };
      deleted.push(id);
      return { tasks, habits: habits.filter((h) => h.id !== id), result: 'ok' };
    default:
      return { tasks, habits, result: 'orden desconocida' };
  }
}

let running: Promise<number> | null = null;

/**
 * Pulls pending orders for this account, applies them on the phone and marks
 * them applied. Returns how many changed something. Never throws.
 */
export function applyInbox(supabase: SupabaseClient, userId: string): Promise<number> {
  if (running) return running;
  running = (async () => {
    try {
      const { data, error } = await supabase
        .from('ritmo_inbox')
        .select('id, op, item')
        .eq('user_id', userId)
        .is('applied_at', null)
        .order('id', { ascending: true })
        .limit(100);
      if (error || !data?.length) return 0;

      let [tasks, habits] = await Promise.all([loadTasks(), loadHabits()]);
      const deleted: string[] = [];
      const results: { id: number; result: string }[] = [];
      const now = Date.now();
      for (const row of data as Row[]) {
        const r = applyOne(row, tasks, habits, deleted, now);
        tasks = r.tasks;
        habits = r.habits;
        results.push({ id: row.id, result: r.result });
      }
      const changed = results.filter((r) => r.result === 'ok').length;
      if (changed) {
        for (const id of deleted) await rememberDeleted(id);
        await Promise.all([saveTasks(tasks), saveHabits(habits)]);
      }

      // Mark them applied (one update per distinct result keeps it to a couple of calls).
      const appliedAt = new Date().toISOString();
      const byResult = new Map<string, number[]>();
      for (const r of results) byResult.set(r.result, [...(byResult.get(r.result) ?? []), r.id]);
      for (const [result, ids] of byResult) {
        await supabase.from('ritmo_inbox').update({ applied_at: appliedAt, result }).in('id', ids);
      }
      return changed;
    } catch {
      return 0;
    } finally {
      running = null;
    }
  })();
  return running;
}
