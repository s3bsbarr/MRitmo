import { registerRootComponent } from 'expo';
import * as Notifications from 'expo-notifications';
import * as TaskManager from 'expo-task-manager';
import { Platform } from 'react-native';

import App from './App';
import { applyAction, resyncAll } from './src/actions';
import { syncNow } from './src/sync';

registerRootComponent(App);

/**
 * Notification buttons (+5 min, Terminé, Empezar, Hecho…) run here when the app
 * is in the background or closed. Must be defined at module scope.
 * 1.10: a "claude_task" push also lands here and syncs (applies Claude's orders).
 */
const NOTIFICATION_TASK = 'ritmo-notification-actions';

if (Platform.OS !== 'web') {
  TaskManager.defineTask<Notifications.NotificationTaskPayload>(NOTIFICATION_TASK, async ({ data }) => {
    if (data && 'actionIdentifier' in data) {
      const response = data as unknown as Notifications.NotificationResponse;
      const action = response.actionIdentifier;
      if (action && action !== Notifications.DEFAULT_ACTION_IDENTIFIER) {
        const payload = (response.notification?.request?.content?.data ?? {}) as { taskId?: string; habitId?: string; sharedId?: string; roomId?: string };
        await applyAction(action, payload, { immediate: true });
        await Notifications.dismissNotificationAsync(response.notification.request.identifier).catch(() => {});
      }
    } else if (data && JSON.stringify(data).includes('"claude_task"')) {
      // 1.10: a push saying Claude changed your tasks arrived with the app closed.
      // Apply it now so its reminders get scheduled without opening the app.
      const r = await syncNow();
      if (r.ok && r.changedLocal) await resyncAll(undefined, { immediate: true });
    }
  });
  Notifications.registerTaskAsync(NOTIFICATION_TASK).catch(() => {});
}

// Home-screen widgets (and live-notification buttons) render and act in headless JS.
if (Platform.OS === 'android') {
  const { registerWidgetTaskHandler } = require('react-native-android-widget');
  const { widgetTaskHandler } = require('./src/widgets/handler');
  registerWidgetTaskHandler(widgetTaskHandler);
}
