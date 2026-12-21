package com.aura.launcher;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** Gives the launcher read access to the phone's real notifications (user must allow it once in Settings). */
public class NotifService extends NotificationListenerService {
    static volatile NotifService inst;

    @Override public void onListenerConnected() { inst = this; MainActivity.notifyChanged(); }
    @Override public void onListenerDisconnected() { inst = null; }
    @Override public void onNotificationPosted(StatusBarNotification s) { MainActivity.notifyChanged(); }
    @Override public void onNotificationRemoved(StatusBarNotification s) { MainActivity.notifyChanged(); }
}
