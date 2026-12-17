package io.cavaliere.tastierausb;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

@SuppressLint("MissingPermission")
public class MainActivity extends Activity implements BtTastiera.Ascolto {

    private static final String[] NOMI = {"Shift sinistro", "Spazio", "Invio", "Esc", "F15 (innocuo)"};
    private static final int[][] TASTI = { // {modifier, usage HID}
        {0x02, 0x00}, {0x00, 0x2C}, {0x00, 0x28}, {0x00, 0x29}, {0x00, 0x6A}
    };
    /** Nomi accettati dal comando remoto /premi?tasto=..., nello stesso ordine di NOMI. */
    private static final String[] CODICI = {"shift", "spazio", "invio", "esc", "f15"};
    private static final int RICHIESTA_PERMESSI = 1;

    private BtTastiera tastiera;
    private ServerComandi server;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView remoto;
    private SharedPreferences prefs;
    private TextView log, stato;
    private Spinner tasto, pc;
    private final List<BluetoothDevice> dispositivi = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("tastiera", MODE_PRIVATE);
        tastiera = new BtTastiera(this, this);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setFitsSystemWindows(true);
        // Android toglie la tastiera appena l'app esce dal primo piano (anche a schermo spento)
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // ...e anche se il tablet si blocca: l'app resta visibile sopra la schermata di blocco
        setShowWhenLocked(true);
        setTurnScreenOn(true);

        TextView titolo = new TextView(this);
        titolo.setText("Tastiera Bluetooth per il PC");
        titolo.setTextSize(24);
        root.addView(titolo);

        TextView info = new TextView(this);
        info.setText("Prima volta: premi Rendi visibile, poi sul PC Impostazioni > Bluetooth > Aggiungi dispositivo"
            + " e scegli \"" + "Tastiera tablet" + "\" (o il nome del tablet). Dopo, scegli il PC qui sotto e premi"
            + " PREMI TASTO anche a PC in sospensione. Tieni l'app aperta in primo piano: lo schermo resta acceso (lascia il tablet in carica).");
        info.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(info);

        stato = new TextView(this);
        stato.setTextSize(18);
        root.addView(stato);

        pc = new Spinner(this);
        root.addView(pc);

        LinearLayout riga = new LinearLayout(this);
        riga.setGravity(Gravity.CENTER);
        Button visibile = new Button(this);
        visibile.setText("Rendi visibile");
        visibile.setOnClickListener(v -> startActivity(
            new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)));
        Button connetti = new Button(this);
        connetti.setText("Collega PC");
        connetti.setOnClickListener(v -> {
            BluetoothDevice d = scelto();
            if (d == null) append("ERRORE: nessun PC abbinato"); else tastiera.connetti(d);
        });
        Button aggiorna = new Button(this);
        aggiorna.setText("Aggiorna elenco");
        aggiorna.setOnClickListener(v -> caricaDispositivi());
        riga.addView(visibile, new LinearLayout.LayoutParams(0, -2, 1));
        riga.addView(connetti, new LinearLayout.LayoutParams(0, -2, 1));
        riga.addView(aggiorna, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(riga);

        tasto = new Spinner(this);
        tasto.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, NOMI));
        root.addView(tasto);

        Button premi = new Button(this);
        premi.setText("PREMI TASTO");
        premi.setTextSize(28);
        premi.setMinHeight(pad * 6);
        premi.setOnClickListener(v -> {
            int i = tasto.getSelectedItemPosition();
            append("> Premi " + NOMI[i]);
            tastiera.premi(TASTI[i][0], TASTI[i][1], scelto());
        });
        root.addView(premi);

        remoto = new TextView(this);
        remoto.setTextIsSelectable(true);
        remoto.setPadding(0, pad / 2, 0, pad / 4);
        root.addView(remoto);
        Button nuovoToken = new Button(this);
        nuovoToken.setText("Nuovo token remoto");
        nuovoToken.setOnClickListener(v -> {
            prefs.edit().putString("token", nuovoToken()).apply();
            avviaServer();
            append("Token remoto cambiato: aggiorna i link salvati");
        });
        root.addView(nuovoToken);

        log = new TextView(this);
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        log.setTextSize(12);
        ScrollView sv = new ScrollView(this);
        sv.addView(log);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
        stato(false, null);
        avviaServer();

        if (Build.VERSION.SDK_INT >= 31 && !permessiOk()) {
            requestPermissions(new String[]{
                Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE}, RICHIESTA_PERMESSI);
        } else {
            parti();
        }
    }

    private boolean permessiOk() {
        return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            && checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code != RICHIESTA_PERMESSI) return;
        if (permessiOk()) parti();
        else append("ERRORE: senza il permesso \"Dispositivi nelle vicinanze\" la tastiera non puo' funzionare");
    }

    private void parti() {
        tastiera.avvia(); // prima: inizializza l'adattatore che serve all'elenco
        caricaDispositivi();
    }

    private void caricaDispositivi() {
        dispositivi.clear();
        dispositivi.addAll(tastiera.abbinati());
        List<String> nomi = new ArrayList<>();
        String ultimo = prefs.getString("pc", null);
        int sel = 0;
        for (int i = 0; i < dispositivi.size(); i++) {
            nomi.add(BtTastiera.nome(dispositivi.get(i)));
            if (dispositivi.get(i).getAddress().equals(ultimo)) sel = i;
        }
        if (nomi.isEmpty()) nomi.add("(nessun dispositivo abbinato)");
        pc.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, nomi));
        pc.setSelection(sel);
    }

    private BluetoothDevice scelto() {
        int i = pc.getSelectedItemPosition();
        if (i >= 0 && i < dispositivi.size()) return dispositivi.get(i);
        return tastiera.dispositivo(prefs.getString("pc", null)); // ultimo PC usato
    }

    @Override
    public void log(String messaggio) {
        if (Looper.myLooper() == Looper.getMainLooper()) append(messaggio);
        else ui.post(() -> append(messaggio));
    }

    private static String nuovoToken() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    /** (Ri)avvia il server dei comandi remoti e mostra gli URL da usare. */
    private void avviaServer() {
        if (server != null) server.ferma();
        String token = prefs.getString("token", null);
        if (token == null) {
            token = nuovoToken();
            prefs.edit().putString("token", token).apply();
        }
        server = new ServerComandi(token, new ServerComandi.Gestore() {
            @Override public String premi(String nome) {
                int i = Arrays.asList(CODICI).indexOf(nome.toLowerCase(Locale.ROOT));
                if (i < 0) return "ERRORE: tasto sconosciuto, usa " + String.join("|", CODICI);
                return sulThreadUi(() -> tastiera.premi(TASTI[i][0], TASTI[i][1], scelto()));
            }
            @Override public String stato() { return sulThreadUi(tastiera::descriviStato); }
            @Override public void log(String m) { MainActivity.this.log(m); }
        });
        server.avvia();
        StringBuilder sb = new StringBuilder("Comando remoto (stessa rete o Tailscale):");
        for (String ip : ServerComandi.indirizzi()) {
            sb.append("\nhttp://").append(ip).append(':').append(ServerComandi.PORTA)
              .append("/premi?token=").append(token);
        }
        remoto.setText(sb);
    }

    private interface Calcolo { String calcola(); }

    /** Il server gira su un altro thread: Bluetooth e interfaccia vanno toccati dal thread principale. */
    private String sulThreadUi(Calcolo c) {
        FutureTask<String> f = new FutureTask<>(c::calcola);
        ui.post(f);
        try {
            return f.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            return "ERRORE: l'app non risponde (" + e + ")";
        }
    }

    @Override
    public void stato(boolean registrata, BluetoothDevice connesso) {
        if (connesso != null) {
            prefs.edit().putString("pc", connesso.getAddress()).apply();
            if (!dispositivi.contains(connesso)) caricaDispositivi();
            int i = dispositivi.indexOf(connesso);
            if (i >= 0) pc.setSelection(i);
        }
        stato.setText(!registrata ? "Stato: tastiera non attiva"
            : connesso == null ? "Stato: pronta, PC non collegato"
            : "Stato: collegata a " + BtTastiera.nome(connesso));
    }

    private void append(String s) {
        String ora = new SimpleDateFormat("HH:mm:ss", Locale.ITALY).format(new Date());
        log.setText("[" + ora + "] " + s + "\n" + log.getText());
    }

    @Override
    protected void onResume() {
        super.onResume();
        tastiera.registraSeServe();
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.ferma();
        tastiera.ferma();
        super.onDestroy();
    }
}
