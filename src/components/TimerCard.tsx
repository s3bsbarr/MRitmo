import { Ionicons } from '@expo/vector-icons';
import { useEffect, useRef, useState } from 'react';
import { LayoutChangeEvent, Text, View } from 'react-native';
import Svg, { Path } from 'react-native-svg';
import * as Haptics from '../haptics';
import { formatClock, formatShort, timeLabel } from '../format';
import { font } from '../theme';
import { Press } from './Press';

/** Red is only for the destructive action, as everywhere else in MRitmo. */
const RED = '#FF453A';
const RED_SOFT = 'rgba(255,69,58,0.20)';

/** "#0A0A0B" + 0.5 → "rgba(10,10,11,0.5)". */
export function alpha(hex: string, a: number) {
  const h = hex.replace('#', '');
  const n = parseInt(h.length === 3 ? h.split('').map((x) => x + x).join('') : h, 16);
  return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${a})`;
}

type Props = {
  title: string;
  /** ms left right now. */
  remaining: number;
  totalMs: number;
  running: boolean;
  started: boolean;
  /** Wall-clock end while running, to show the bell time. */
  endsAt: number | null;
  /** Card and text colors: a dark card in light mode, a raised one in dark mode. */
  bg: string;
  fg: string;
  border?: string;
  /** "row": buttons beside the time (Foco). "stack": time across the full width, buttons below (full screen). */
  layout?: 'row' | 'stack';
  /** Upper bound for the digits (the full screen caps them by the screen height). */
  maxSize?: number;
  onPrimary: () => void;
  onDone: () => void;
  onCancel: () => void;
};

const STROKE = 5;
const INSET = 9;

/** Rounded rectangle traced clockwise from the top center, like a timer ring. */
function ringPath(w: number, h: number, r: number) {
  const i = INSET;
  const R = Math.max(0, Math.min(r, (w - 2 * i) / 2, (h - 2 * i) / 2));
  return [
    `M ${w / 2} ${i}`,
    `H ${w - i - R}`,
    `A ${R} ${R} 0 0 1 ${w - i} ${i + R}`,
    `V ${h - i - R}`,
    `A ${R} ${R} 0 0 1 ${w - i - R} ${h - i}`,
    `H ${i + R}`,
    `A ${R} ${R} 0 0 1 ${i} ${h - i - R}`,
    `V ${i + R}`,
    `A ${R} ${R} 0 0 1 ${i + R} ${i}`,
    'Z',
  ].join(' ');
}

function ringLength(w: number, h: number, r: number) {
  const W = w - 2 * INSET;
  const H = h - 2 * INSET;
  const R = Math.max(0, Math.min(r, W / 2, H / 2));
  return 2 * (W - 2 * R) + 2 * (H - 2 * R) + 2 * Math.PI * R;
}

/**
 * The running focus as one card: what is running on top, the time as large as
 * the card allows, pause / resume on the left and cancel on the right. The
 * border is the countdown: the lit part is the time left, and it drains
 * clockwise from the top center.
 */
export function TimerCard({
  title,
  remaining,
  totalMs,
  running,
  started,
  endsAt,
  bg,
  fg,
  border,
  layout = 'row',
  maxSize = 999,
  onPrimary,
  onDone,
  onCancel,
}: Props) {
  const [box, setBox] = useState({ w: 0, h: 0 });
  const [timeWidth, setTimeWidth] = useState(0);
  const [armed, setArmed] = useState(false);
  const disarm = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => () => {
    if (disarm.current) clearTimeout(disarm.current);
  }, []);

  const finished = remaining === 0;
  const clock = formatClock(remaining / 1000);
  const left = totalMs === 0 ? 0 : Math.min(1, Math.max(0, remaining / totalMs));
  const stack = layout === 'stack';
  const cardRadius = stack ? 44 : 40;
  const ringRadius = cardRadius - INSET;

  // Inter Bold, tabular, tight tracking: "13:12" is about 2.6 em wide, "1:24:13" about 4.1.
  const size = timeWidth === 0 ? 0 : Math.min(Math.floor(timeWidth / (clock.length > 5 ? 3.6 : 2.72)), maxSize);
  const circle = stack ? 76 : 52;

  const muted = alpha(fg, 0.55);
  const track = alpha(fg, 0.16);

  const meta = armed
    ? 'Toca la X otra vez para cancelar'
    : finished
      ? 'Tiempo cumplido'
      : running && endsAt !== null
        ? `${timeLabel(endsAt)} · bloque de ${formatShort(Math.round(totalMs / 60000))}`
        : started
          ? 'En pausa'
          : `Bloque de ${formatShort(Math.round(totalMs / 60000))}`;
  const metaIcon: keyof typeof Ionicons.glyphMap | null = armed
    ? null
    : finished
      ? 'checkmark-circle'
      : running
        ? 'notifications'
        : started
          ? 'pause'
          : 'time-outline';

  const cancel = () => {
    if (armed) {
      if (disarm.current) clearTimeout(disarm.current);
      setArmed(false);
      onCancel();
      return;
    }
    Haptics.notificationAsync(Haptics.NotificationFeedbackType.Warning).catch(() => {});
    setArmed(true);
    disarm.current = setTimeout(() => setArmed(false), 3000);
  };

  const primary = finished
    ? { icon: 'checkmark' as const, label: 'Terminé', onPress: onDone }
    : running
      ? { icon: 'pause' as const, label: 'Pausar', onPress: onPrimary }
      : { icon: 'play' as const, label: started ? 'Seguir' : 'Empezar', onPress: onPrimary };

  const primaryButton = (
    <Press
      onPress={primary.onPress}
      accessibilityRole="button"
      accessibilityLabel={primary.label}
      style={{
        width: circle,
        height: circle,
        borderRadius: circle / 2,
        // Starting, resuming or finishing is the main action: filled. Pausing is quieter.
        backgroundColor: running && !finished ? alpha(fg, 0.14) : fg,
        alignItems: 'center',
        justifyContent: 'center',
      }}
    >
      <Ionicons
        name={primary.icon}
        size={Math.round(circle * 0.42)}
        color={running && !finished ? fg : bg}
        style={primary.icon === 'play' ? { marginLeft: 3 } : undefined}
      />
    </Press>
  );

  const cancelButton = (
    <Press
      onPress={cancel}
      accessibilityRole="button"
      accessibilityLabel={armed ? 'Confirmar cancelar el foco' : 'Cancelar el foco'}
      accessibilityHint="La tarea sigue pendiente"
      style={{
        width: circle,
        height: circle,
        borderRadius: circle / 2,
        backgroundColor: armed ? RED : RED_SOFT,
        alignItems: 'center',
        justifyContent: 'center',
      }}
    >
      <Ionicons name="close" size={Math.round(circle * 0.5)} color={armed ? '#FFFFFF' : RED} />
    </Press>
  );

  const time = (
    <View style={{ flex: stack ? undefined : 1, alignSelf: stack ? 'stretch' : undefined }} onLayout={(e: LayoutChangeEvent) => setTimeWidth(e.nativeEvent.layout.width)}>
      {size > 0 && (
        <Text
          style={{
            fontFamily: font.bold,
            fontSize: size,
            lineHeight: Math.round(size * 1.1),
            letterSpacing: -size * 0.045,
            color: fg,
            textAlign: 'center',
            fontVariant: ['tabular-nums'],
            includeFontPadding: false,
          }}
          numberOfLines={1}
          adjustsFontSizeToFit
          accessibilityLabel={finished ? 'Tiempo cumplido' : `Quedan ${clock}`}
          accessibilityLiveRegion="polite"
        >
          {clock}
        </Text>
      )}
    </View>
  );

  const metaLine = (
    <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 6 }}>
      {metaIcon && <Ionicons name={metaIcon} size={stack ? 16 : 14} color={armed ? RED : muted} />}
      <Text
        style={{ fontFamily: font.medium, fontSize: stack ? 16 : 14, letterSpacing: -0.1, color: armed ? RED : muted, fontVariant: ['tabular-nums'] }}
        numberOfLines={1}
      >
        {meta}
      </Text>
    </View>
  );

  const L = box.w > 0 ? ringLength(box.w, box.h, ringRadius) : 0;
  const lit = finished ? 1 : left;

  return (
    <View
      onLayout={(e) => setBox({ w: e.nativeEvent.layout.width, h: e.nativeEvent.layout.height })}
      style={{
        backgroundColor: bg,
        borderRadius: cardRadius,
        borderWidth: border ? 1 : 0,
        borderColor: border,
        paddingHorizontal: stack ? 26 : 19,
        paddingTop: stack ? 34 : 28,
        paddingBottom: stack ? 30 : 26,
      }}
    >
      {box.w > 0 && (
        <Svg width={box.w} height={box.h} style={{ position: 'absolute', left: border ? -1 : 0, top: border ? -1 : 0 }} pointerEvents="none">
          <Path d={ringPath(box.w, box.h, ringRadius)} stroke={track} strokeWidth={STROKE} fill="none" />
          {lit > 0.002 && (
            <Path
              d={ringPath(box.w, box.h, ringRadius)}
              stroke={fg}
              strokeWidth={STROKE}
              strokeLinecap="round"
              fill="none"
              strokeDasharray={[lit * L, L]}
              strokeDashoffset={-(1 - lit) * L}
            />
          )}
        </Svg>
      )}

      <Text
        style={{
          fontFamily: font.semibold,
          fontSize: stack ? 20 : 16,
          lineHeight: stack ? 26 : 21,
          letterSpacing: -0.3,
          color: fg,
          textAlign: 'center',
          paddingHorizontal: space(stack),
        }}
        numberOfLines={2}
      >
        {title}
      </Text>

      {stack ? (
        <>
          <View style={{ marginTop: 14 }}>{time}</View>
          <View style={{ marginTop: 6 }}>{metaLine}</View>
          <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginTop: 28 }}>
            {primaryButton}
            {cancelButton}
          </View>
        </>
      ) : (
        <>
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8, marginTop: 10 }}>
            {primaryButton}
            {time}
            {cancelButton}
          </View>
          <View style={{ marginTop: 6 }}>{metaLine}</View>
        </>
      )}
    </View>
  );
}

/** Keeps the title clear of the rounded corners of the ring. */
function space(stack: boolean) {
  return stack ? 12 : 20;
}
