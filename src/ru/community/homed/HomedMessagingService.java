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
            // картинка к пушу (data.image — публичный URL с релея; агент заливает кадр камеры)
            android.graphics.Bitmap bmp = null;
            try {
                String imgUrl = data != null ? data.get("image") : null;
                if (imgUrl != null && !imgUrl.trim().isEmpty()) bmp = Push.downloadImage(imgUrl, 5000);
            } catch (Throwable ignored) { }
            Push.ensureChannel(this);
            boolean fg = MainActivity.deliverPushToForeground(title, body, bmp);
            if (fg) {
                // приложение открыто — плашка в приложении + обычное уведомление
                Push.show(this, title, body, -1L, Push.NOTIFY_ID, bmp);
            } else {
                // приложение закрыто/в фоне — запоминаем и покажем списком при открытии;
                // у каждого уведомления свой id, чтобы они не перекрывали друг друга в шторке
                long pid = Push.storeUnseen(this, title, body);
                int nid = Push.nextNotifyId(this);
                Push.show(this, title, body, pid, nid, bmp);
            }
            Log.d(TAG, "push received: " + title + (fg ? " (fg)" : " (queued)") + (bmp != null ? " +img" : ""));
        } catch (Throwable t) {
            Log.w(TAG, "onMessageReceived error", t);
        }
    }
}
