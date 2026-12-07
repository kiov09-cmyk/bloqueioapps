package com.meuatalho.blocker;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityManager;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class WatchdogService extends Service {

    private static final String TAG = "WatchdogService";
    private static final String CHANNEL = "watchdog";

    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable checagem = new Runnable() {
        @Override
        public void run() {
            verificar();
            handler.postDelayed(this, ConfigHelper.getIntervaloWatchdog(WatchdogService.this));
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        criarCanal();
        startForeground(9001, montarNotificacao());

        recuperarEstadoAoIniciar();
        handler.removeCallbacks(checagem);
        handler.post(checagem);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(checagem);
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        Log.d(TAG, "onTaskRemoved: app removido dos recentes, zerando liberacoes e indo para Home");
        zerarLiberacoes();
        irParaHome();
    }

    private void verificar() {
        try {
            boolean ativo = servicoDeAcessibilidadeAtivo();
            if (!ativo) {
                Log.d(TAG, "BlockerService nao esta ativo, tentando reativar e indo para Home");
                AccessibilityHelper.ativar(this);
                zerarLiberacoes();
                irParaHome();
            }

            SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE | MODE_MULTI_PROCESS);
            Set<String> blocked = prefs.getStringSet("blocked_apps", new HashSet<>());
            long agora = System.currentTimeMillis();
            boolean expirouAlgum = false;
            SharedPreferences.Editor ed = prefs.edit();

            for (String pkg : blocked) {
                long until = prefs.getLong("unlock_" + pkg, 0L);
                if (until > 0L && agora > until) {
                    ed.putLong("unlock_" + pkg, 0L);
                    expirouAlgum = true;
                    Log.d(TAG, "Watchdog detectou expiracao em " + pkg + ", zerando e indo para Home");
                }
            }

            if (expirouAlgum) {
                ed.commit();
                irParaHome();
            }
        } catch (Exception e) {
            Log.e(TAG, "erro na verificacao do watchdog: " + e.getMessage(), e);
        }
    }

    private boolean servicoDeAcessibilidadeAtivo() {
        AccessibilityManager am = (AccessibilityManager) getSystemService(Context.ACCESSIBILITY_SERVICE);
        if (am == null) return false;
        List<AccessibilityServiceInfo> lista =
                am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
        for (AccessibilityServiceInfo info : lista) {
            String id = info.getId();
            if (id != null && id.contains("com.meuatalho.blocker") && id.contains("BlockerService")) {
                return true;
            }
        }
        return false;
    }

    private void zerarLiberacoes() {
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE | MODE_MULTI_PROCESS);
        Set<String> blocked = prefs.getStringSet("blocked_apps", new HashSet<>());
        SharedPreferences.Editor ed = prefs.edit();
        for (String pkg : blocked) {
            ed.putLong("unlock_" + pkg, 0L);
        }
        ed.commit();
    }

    private String obterPacoteEmPrimeiroPlano() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
                if (usm != null) {
                    long fim = System.currentTimeMillis();
                    long inicio = fim - 600_000L;
                    UsageEvents events = usm.queryEvents(inicio, fim);
                    UsageEvents.Event ev = new UsageEvents.Event();
                    String ultimoPkg = null;
                    while (events.hasNextEvent()) {
                        events.getNextEvent(ev);
                        int type = ev.getEventType();
                        boolean foreground = (type == UsageEvents.Event.MOVE_TO_FOREGROUND)
                                || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                                && type == UsageEvents.Event.ACTIVITY_RESUMED);
                        if (foreground && ev.getPackageName() != null) {
                            ultimoPkg = ev.getPackageName();
                        }
                    }
                    return ultimoPkg;
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "erro ao consultar UsageStatsManager: " + e.getMessage(), e);
        }
        return null;
    }

    private void irParaHome() {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(home);
        } catch (Exception e) {
            Log.e(TAG, "erro ao ir para Home: " + e.getMessage(), e);
        }
    }

    private void criarCanal() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL, "Monitor de bloqueio", NotificationManager.IMPORTANCE_MIN);
            nm.createNotificationChannel(ch);
        }
    }

    private Notification montarNotificacao() {
        return new Notification.Builder(this, CHANNEL)
                .setContentTitle("Bloqueio de Apps ativo")
                .setContentText("Monitorando o serviço de acessibilidade")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setOngoing(true)
                .build();
    }

    private boolean chaveRelacionadaATimer(String key) {
        if (key == null) return false;
        return key.startsWith("unlock_")
                || key.contains("tempo")
                || key.contains("timer")
                || key.contains("liber")
                || key.contains("expir")
                || key.contains("fim")
                || key.contains("ate");
    }

    private void recuperarEstadoAoIniciar() {
        try {
            SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE | MODE_MULTI_PROCESS);
            boolean houvePendencia = false;
            for (String k : prefs.getAll().keySet()) {
                if (chaveRelacionadaATimer(k)) {
                    Object v = prefs.getAll().get(k);
                    if ((v instanceof Long && ((Long) v) > 0L) || (v instanceof Integer && ((Integer) v) > 0)) {
                        houvePendencia = true;
                        break;
                    }
                }
            }

            zerarLiberacoes();

            SharedPreferences.Editor ed = prefs.edit();
            boolean alterou = false;
            for (String k : prefs.getAll().keySet()) {
                if (chaveRelacionadaATimer(k)) {
                    Object v = prefs.getAll().get(k);
                    if (v instanceof Long && ((Long) v) > 0L) {
                        ed.putLong(k, 0L);
                        alterou = true;
                    } else if (v instanceof Integer && ((Integer) v) > 0) {
                        ed.putInt(k, 0);
                        alterou = true;
                    }
                }
            }
            if (alterou) {
                ed.commit();
                houvePendencia = true;
            }

            String fgPkg = obterPacoteEmPrimeiroPlano();
            Set<String> blocked = prefs.getStringSet("blocked_apps", new HashSet<>());
            boolean fgBloqueadoSemTimer = fgPkg != null
                    && !fgPkg.equals(getPackageName())
                    && blocked.contains(fgPkg)
                    && prefs.getLong("unlock_" + fgPkg, 0L) <= 0L;

            boolean acessAtiva = servicoDeAcessibilidadeAtivo();
            Log.d(TAG, "recuperarEstadoAoIniciar: pendencia=" + houvePendencia
                    + " fgPkg=" + fgPkg
                    + " fgBloqueadoSemTimer=" + fgBloqueadoSemTimer
                    + " acessAtiva=" + acessAtiva);

            if (houvePendencia || fgBloqueadoSemTimer || !acessAtiva) {
                irParaHome();
            }
        } catch (Exception e) {
            Log.e(TAG, "erro em recuperarEstadoAoIniciar: " + e.getMessage(), e);
        }
    }
}
