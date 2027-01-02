package ru.community.homed;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpTransceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.VideoTrack;

import java.util.ArrayList;

/**
 * Живой поток камеры HOMEd по WebRTC (сервис camera, action getStream — как у homed-web):
 * SDP-offer уходит в command/camera {action:getStream,id,device,sdp}, сервис через go2rtc
 * присылает answer в топик camera {"id":..., "sdp":...}. Видео рисуется в SurfaceViewRenderer.
 */
public class CamRtc implements HomedClient.CameraListener {
    private static final String TAG = "HOMEdRtc";

    public interface Listener {
        void onState(String state);  // человекочитаемое состояние для подсказки
        void onFailed(String error); // не получилось — caller остаётся на снимках
    }

    private static final int MAX_ATTEMPTS = 3;
    private static final long ANSWER_TIMEOUT_MS = 9000;
    private static final long GATHER_MAX_MS = 1000;

    private final Context ctx;
    private final HomedClient client;
    private final String deviceId;
    private final boolean subStream;
    private final VideoTextureView renderer;
    private final Listener listener;
    private final Handler h = new Handler(Looper.getMainLooper());

    private EglBase eglBase;
    private PeerConnectionFactory factory;
    private PeerConnection pc;
    private VideoTrack videoTrack;
    private String reqId;
    private boolean answered;
    private boolean iceFailedThisSession;
    private int attempts = 0;
    private int sessionGen = 0;
    private int seq = 0;
    private boolean stopped = false;

    public CamRtc(Context ctx, HomedClient client, String deviceId, boolean subStream,
                  VideoTextureView renderer, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.client = client;
        this.deviceId = deviceId;
        this.subStream = subStream;
        this.renderer = renderer;
        this.listener = listener;
    }

    public void start() {
        h.post(() -> {
            if (stopped) return;
            try {
                client.addCameraListener(this);
                initRenderer();
                startSession();
            } catch (Throwable t) {
                fail("init: " + t);
            }
        });
    }

    private void initRenderer() {
        if (renderer == null) return;
        eglBase = EglBase.create();
        if (eglBase == null) throw new IllegalStateException("EglBase недоступен");
        renderer.init(eglBase.getEglBaseContext());
    }

    private synchronized void startSession() {
        if (stopped) return;
        teardownSession();
        attempts++;
        final int gen = ++sessionGen;
        answered = false;
        iceFailedThisSession = false;
        try {
            if (factory == null) {
                PeerConnectionFactory.initialize(
                        PeerConnectionFactory.InitializationOptions.builder(ctx)
                                .setEnableInternalTracer(false)
                                .createInitializationOptions());
                factory = PeerConnectionFactory.builder()
                        .setVideoDecoderFactory(new DefaultVideoDecoderFactory(eglBase.getEglBaseContext()))
                        .setVideoEncoderFactory(new DefaultVideoEncoderFactory(eglBase.getEglBaseContext(), true, true))
                        .createPeerConnectionFactory();
            }
            PeerConnection.RTCConfiguration cfg = new PeerConnection.RTCConfiguration(new ArrayList<PeerConnection.IceServer>());
            cfg.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
            cfg.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
            pc = factory.createPeerConnection(cfg, pcObserver);
            if (pc == null) {
                fail("соединение не создано");
                return;
            }
            RtpTransceiver.RtpTransceiverInit init = new RtpTransceiver.RtpTransceiverInit(
                    RtpTransceiver.RtpTransceiverDirection.RECV_ONLY);
            pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, init);
            reqId = "rtc" + (seq++);
            final String rid = reqId;
            Log.d(TAG, "session " + attempts + " offer  id=" + rid);
            listener.onState("подключение к потоку…");
            pc.createOffer(new SdpAdapter() {
                @Override
                public void onCreateSuccess(final SessionDescription offer) {
                    if (gen != sessionGen || stopped || pc == null) return;
                    pc.setLocalDescription(new SdpAdapter() {
                        @Override
                        public void onSetSuccess() {
                            if (gen != sessionGen) return;
                            h.postDelayed(() -> sendOfferWhenGathered(rid, gen, 0), 150);
                        }

                        @Override
                        public void onSetFailure(String e) {
                            if (gen != sessionGen) return;
                            retry("setLocal: " + e);
                        }
                    }, offer);
                }

                @Override
                public void onCreateFailure(String e) {
                    if (gen != sessionGen) return;
                    retry("offer: " + e);
                }
            }, new MediaConstraints());
        } catch (Throwable t) {
            retry("session: " + t);
        }
    }

    private void sendOfferWhenGathered(final String rid, final int gen, final int waitedMs) {
        if (stopped || pc == null || gen != sessionGen || !rid.equals(reqId)) return;
        boolean complete = pc.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE;
        if (!complete && waitedMs < GATHER_MAX_MS) {
            h.postDelayed(() -> sendOfferWhenGathered(rid, gen, waitedMs + 150), 150);
            return;
        }
        SessionDescription ld = pc.getLocalDescription();
        if (ld == null) {
            retry("нет local description");
            return;
        }
        Log.d(TAG, "send offer id=" + rid + " gathered=" + complete + " len=" + ld.description.length());
        client.cameraGetStream(rid, deviceId, subStream, ld.description);
        h.postDelayed(() -> {
            if (!stopped && gen == sessionGen && rid.equals(reqId) && !answered && !iceFailedThisSession) retry("нет ответа от сервиса");
        }, ANSWER_TIMEOUT_MS);
    }

    @Override
    public void onCameraMessage(final JSONObject msg) {
        if (msg == null) return;
        final String id = msg.optString("id", "");
        if (reqId == null || !reqId.equals(id)) return;
        h.post(() -> {
            if (stopped || pc == null || !id.equals(reqId)) return;
            final int gen = sessionGen;
            if (msg.has("sdp") && !msg.optString("sdp", "").isEmpty()) {
                String sdp = msg.optString("sdp", "");
                answered = true;
                Log.d(TAG, "got answer id=" + id + " len=" + sdp.length());
                pc.setRemoteDescription(new SdpAdapter() {
                    @Override
                    public void onSetSuccess() {
                        if (gen != sessionGen) return;
                        Log.d(TAG, "remote description set");
                        listener.onState("соединение…");
                    }

                    @Override
                    public void onSetFailure(String e) {
                        if (gen != sessionGen) return;
                        retry("setRemote: " + e);
                    }
                }, new SessionDescription(SessionDescription.Type.ANSWER, sdp));
            } else if (msg.has("error")) {
                retry("сервис: " + msg.optString("error", "ошибка"));
            }
        });
    }

    private final PeerConnection.Observer pcObserver = new PeerConnection.Observer() {
        @Override
        public void onSignalingChange(PeerConnection.SignalingState state) { }

        @Override
        public void onIceConnectionChange(final PeerConnection.IceConnectionState state) {
            Log.d(TAG, "ice " + state);
            h.post(() -> {
                if (stopped) return;
                if (state == PeerConnection.IceConnectionState.CONNECTED || state == PeerConnection.IceConnectionState.COMPLETED) {
                    listener.onState("поток подключён");
                } else if (state == PeerConnection.IceConnectionState.DISCONNECTED) {
                    listener.onState("поток прервался…");
                } else if (state == PeerConnection.IceConnectionState.FAILED) {
                    iceFailedThisSession = true;
                    retry("ICE failed");
                }
            });
        }

        @Override
        public void onIceConnectionReceivingChange(boolean receiving) { }

        @Override
        public void onIceGatheringChange(PeerConnection.IceGatheringState state) { }

        @Override
        public void onIceCandidate(IceCandidate candidate) { }

        @Override
        public void onIceCandidatesRemoved(IceCandidate[] candidates) { }

        @Override
        public void onAddStream(MediaStream stream) { }

        @Override
        public void onRemoveStream(MediaStream stream) { }

        @Override
        public void onDataChannel(DataChannel channel) { }

        @Override
        public void onRenegotiationNeeded() { }

        @Override
        public void onAddTrack(RtpReceiver receiver, MediaStream[] streams) { }

        @Override
        public void onTrack(RtpTransceiver tr) {
            MediaStreamTrack t = tr != null && tr.getReceiver() != null ? tr.getReceiver().track() : null;
            if (!(t instanceof VideoTrack)) return;
            final VideoTrack vt = (VideoTrack) t;
            Log.d(TAG, "video track: " + vt.id());
            h.post(() -> {
                if (stopped || renderer == null) return;
                if (videoTrack != null) {
                    try { videoTrack.removeSink(renderer); } catch (Throwable ignored) { }
                }
                videoTrack = vt;
                vt.setEnabled(true);
                vt.addSink(renderer);
            });
        }
    };

    private void retry(final String err) {
        if (stopped) return;
        Log.d(TAG, "retry (" + attempts + "): " + err);
        h.post(() -> {
            if (stopped) return;
            if (attempts >= MAX_ATTEMPTS) {
                fail(err);
                return;
            }
            startSession();
        });
    }

    private void fail(String err) {
        if (stopped) return;
        Log.d(TAG, "failed: " + err);
        stopped = true;
        listener.onFailed(err);
        releaseAll();
    }

    private void teardownSession() {
        if (videoTrack != null && renderer != null) {
            try { videoTrack.removeSink(renderer); } catch (Throwable ignored) { }
        }
        videoTrack = null;
        if (pc != null) {
            try { pc.dispose(); } catch (Throwable ignored) { }
        }
        pc = null;
    }

    /** Остановить поток и освободить ресурсы (рендерер тоже освобождается — вызывать до удаления вида). */
    public void stop() {
        if (stopped && factory == null && eglBase == null) return;
        stopped = true;
        h.post(this::releaseAll);
    }

    private void releaseAll() {
        try { client.removeCameraListener(this); } catch (Throwable ignored) { }
        teardownSession();
        if (renderer != null) {
            try { renderer.release(); } catch (Throwable ignored) { }
        }
        if (factory != null) {
            try { factory.dispose(); } catch (Throwable ignored) { }
            factory = null;
        }
        if (eglBase != null) {
            try { eglBase.release(); } catch (Throwable ignored) { }
            eglBase = null;
        }
    }

    private static abstract class SdpAdapter implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription sdp) { }
        @Override public void onSetSuccess() { }
        @Override public void onCreateFailure(String error) { }
        @Override public void onSetFailure(String error) { }
    }
}
