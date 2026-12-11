package com.leon.superisland.applock;

import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.function.Consumer;

/** 在两个已注入宿主之间传送经过发送者与协议校验的完整消息。 */
public final class AppLockEventTransport {
    private final Context context;
    private final boolean sourceSide;
    private final BroadcastReceiver receiver;

    public AppLockEventTransport(Context host, boolean sourceSide,
            Consumer<AppLockEventProtocol.Event> onEvent,
            Consumer<AppLockEventProtocol.Command> onCommand) {
        if (Build.VERSION.SDK_INT < 34) throw new IllegalStateException("需要发送方身份 API");
        Context application = host.getApplicationContext();
        context = application == null ? host : application;
        this.sourceSide = sourceSide;
        String expectedHost = sourceSide ? AppLockEventProtocol.SECURITY_CENTER : AppLockEventProtocol.SYSTEM_UI;
        if (!expectedHost.equals(context.getPackageName())
                || context.checkSelfPermission(AppLockEventProtocol.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("宿主包名或消息权限不足");
        }
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent intent) {
                try {
                    String sender = sourceSide ? AppLockEventProtocol.SYSTEM_UI : AppLockEventProtocol.SECURITY_CENTER;
                    String action = sourceSide ? AppLockEventProtocol.COMMAND_ACTION : AppLockEventProtocol.EVENT_ACTION;
                    if (!action.equals(intent.getAction()) || !sender.equals(getSentFromPackage())
                            || context.getPackageManager().getApplicationInfo(sender, 0).uid != getSentFromUid()
                            || intent.getIntExtra("version", -1) != AppLockEventProtocol.VERSION) return;
                    long now = SystemClock.elapsedRealtime();
                    if (sourceSide) {
                        AppLockEventProtocol.Command command = readCommand(intent);
                        if (command.validAt(now) && onCommand != null) onCommand.accept(command);
                    } else {
                        AppLockEventProtocol.Event event = readEvent(intent);
                        if (event.validAt(now) && onEvent != null) onEvent.accept(event);
                    }
                } catch (Throwable error) {
                    AppLockRuntimeTrace.error("MESSAGE_REJECTED", error);
                }
            }
        };
        context.registerReceiver(receiver, new IntentFilter(sourceSide
                        ? AppLockEventProtocol.COMMAND_ACTION : AppLockEventProtocol.EVENT_ACTION),
                AppLockEventProtocol.PERMISSION, new Handler(Looper.getMainLooper()), Context.RECEIVER_EXPORTED);
    }

    public boolean sendEvent(AppLockEventProtocol.Event event) {
        if (!sourceSide || !event.validAt(SystemClock.elapsedRealtime())) return false;
        Intent intent = base(AppLockEventProtocol.EVENT_ACTION, AppLockEventProtocol.SYSTEM_UI);
        intent.putExtra("source", event.sourceEpoch).putExtra("renderer", event.rendererEpoch)
                .putExtra("session", event.sessionId).putExtra("started", event.startedAtMs)
                .putExtra("attempt", event.attemptId).putExtra("sequence", event.sequence)
                .putExtra("at", event.occurredAtMs).putExtra("lease", event.leaseId)
                .putExtra("user", event.userId).putExtra("display", event.displayId)
                .putExtra("state", event.state).putExtra("kind", event.authKind)
                .putExtra("foreground", event.foreground).putExtra("retry", event.retryAllowed)
                .putExtra("local", event.localFace).putExtra("visual", event.visualSupported)
                .putExtra("accepted", event.acceptedAtMs)
                .putExtra("released", event.releasedAtMs).putExtra("hidden", event.hiddenAtMs);
        return send(intent);
    }

    public boolean sendCommand(AppLockEventProtocol.Command command) {
        if (sourceSide || !command.validAt(SystemClock.elapsedRealtime())) return false;
        Intent intent = base(AppLockEventProtocol.COMMAND_ACTION, AppLockEventProtocol.SECURITY_CENTER);
        intent.putExtra("source", command.sourceEpoch).putExtra("renderer", command.rendererEpoch)
                .putExtra("session", command.sessionId).putExtra("attempt", command.attemptId)
                .putExtra("sequence", command.sequence).putExtra("at", command.occurredAtMs)
                .putExtra("lease", command.leaseId).putExtra("command", command.action);
        return send(intent);
    }

    private Intent base(String action, String target) {
        return new Intent(action).setPackage(target).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("version", AppLockEventProtocol.VERSION);
    }

    private boolean send(Intent intent) {
        try {
            context.sendBroadcast(intent, AppLockEventProtocol.PERMISSION,
                    BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
            return true;
        } catch (Throwable error) {
            AppLockRuntimeTrace.error("MESSAGE_SEND_FAILED", error);
            return false;
        }
    }

    private static AppLockEventProtocol.Event readEvent(Intent intent) {
        AppLockEventProtocol.Event event = new AppLockEventProtocol.Event();
        event.sourceEpoch = intent.getStringExtra("source");
        event.rendererEpoch = intent.getStringExtra("renderer");
        event.sessionId = intent.getLongExtra("session", -1);
        event.startedAtMs = intent.getLongExtra("started", -1);
        event.attemptId = intent.getLongExtra("attempt", -1);
        event.sequence = intent.getLongExtra("sequence", -1);
        event.occurredAtMs = intent.getLongExtra("at", -1);
        event.leaseId = intent.getLongExtra("lease", -1);
        event.userId = intent.getIntExtra("user", -1);
        event.displayId = intent.getIntExtra("display", -1);
        event.state = intent.getStringExtra("state");
        event.authKind = intent.getStringExtra("kind");
        event.foreground = intent.getBooleanExtra("foreground", false);
        event.retryAllowed = intent.getBooleanExtra("retry", false);
        event.localFace = intent.getBooleanExtra("local", false);
        event.visualSupported = intent.getBooleanExtra("visual", false);
        event.acceptedAtMs = intent.getLongExtra("accepted", -1);
        event.releasedAtMs = intent.getLongExtra("released", -1);
        event.hiddenAtMs = intent.getLongExtra("hidden", -1);
        return event;
    }

    private static AppLockEventProtocol.Command readCommand(Intent intent) {
        AppLockEventProtocol.Command command = new AppLockEventProtocol.Command();
        command.sourceEpoch = intent.getStringExtra("source");
        command.rendererEpoch = intent.getStringExtra("renderer");
        command.sessionId = intent.getLongExtra("session", -1);
        command.attemptId = intent.getLongExtra("attempt", -1);
        command.sequence = intent.getLongExtra("sequence", -1);
        command.occurredAtMs = intent.getLongExtra("at", -1);
        command.leaseId = intent.getLongExtra("lease", -1);
        command.action = intent.getStringExtra("command");
        return command;
    }
}
