package ru.community.homed;

import android.util.Log;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Map;

/**
 * Приём push-уведомлений FCM.
 * - onNewToken: новый токен сохраняем и сразу отправляем на сервер HOMEd.
 * - onMessageReceived: показываем уведомление сами (data-сообщения и сообщения, пришедшие
 *   на переднем плане). Для notification-сообщений в фоне уведомление показывает сама Google.
 */
public class HomedMessagingService extends FirebaseMessagingService {
    private static final String TAG = "HOMEdPush";

    @Override
    public void onNewToken(String token) {
        super.onNewToken(token);
        try {
            if (token == null || token.isEmpty()) return;
            new Settings(this).saveFcmToken(token);
            HomedClient c = HomedClient.active;
            if (c != null) c.sendPushToken(token);
        } catch (Throwable t) {
            Log.w(TAG, "onNewToken error", t);
        }
    }

    @Override
    public void onMessageReceived(RemoteMessage msg) {
        try {
            Map<String, String> data = msg.getData();
            String title = null, body = null;
            RemoteMessage.Notification n = msg.getNotification();
            if (n != null) {
                title = n.getTitle();
                body = n.getBody();
            }
            if (title == null || title.isEmpty()) title = data.get("title");
            if (body == null || body.isEmpty()) body = data.get("body");
            if (body == null || body.isEmpty()) body = data.get("message");
            if (title == null || title.isEmpty()) title = "HAMSTERd";
            if (body == null) body = "";
            Push.ensureChannel(this);
            Push.show(this, title, body);
            MainActivity.deliverPushToForeground(title, body);
            Log.d(TAG, "push received: " + title);
        } catch (Throwable t) {
            Log.w(TAG, "onMessageReceived error", t);
        }
    }
}
