package io.cavaliere.tastierausb;

import android.app.Activity;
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

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final String[] NOMI = {"Shift sinistro", "Spazio", "Invio", "Esc", "F15 (innocuo)"};
    private static final int[][] TASTI = { // {modifier, usage HID}
        {0x02, 0x00}, {0x00, 0x2C}, {0x00, 0x28}, {0x00, 0x29}, {0x00, 0x6A}
    };

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView log;
    private Spinner tasto;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView titolo = new TextView(this);
        titolo.setText("Tastiera USB per il PC");
        titolo.setTextSize(24);
        root.addView(titolo);

        TextView info = new TextView(this);
        info.setText("Collega il tablet al PC con il cavo USB, premi Attiva, poi Premi tasto. Serve il root.");
        info.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(info);

        tasto = new Spinner(this);
        tasto.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, NOMI));
        root.addView(tasto);

        Button premi = new Button(this);
        premi.setText("PREMI TASTO");
        premi.setTextSize(28);
        premi.setMinHeight(pad * 6);
        premi.setOnClickListener(v -> {
            int[] t = TASTI[tasto.getSelectedItemPosition()];
            run("Premi " + NOMI[tasto.getSelectedItemPosition()], () -> HidGadget.press(t[0], t[1]));
        });

        LinearLayout riga = new LinearLayout(this);
        riga.setGravity(Gravity.CENTER);
        Button attiva = new Button(this);
        attiva.setText("Attiva");
        attiva.setOnClickListener(v -> run("Attiva", HidGadget::enable));
        Button disattiva = new Button(this);
        disattiva.setText("Disattiva");
        disattiva.setOnClickListener(v -> run("Disattiva", HidGadget::disable));
        riga.addView(attiva, new LinearLayout.LayoutParams(0, -2, 1));
        riga.addView(disattiva, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(riga);
        root.addView(premi);

        log = new TextView(this);
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        log.setTextSize(12);
        ScrollView sv = new ScrollView(this);
        sv.addView(log);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
    }

    private interface Azione { String esegui(); }

    private void run(String nome, Azione a) {
        append("> " + nome);
        bg.execute(() -> {
            String r = a.esegui();
            ui.post(() -> append(r));
        });
    }

    private void append(String s) {
        String ora = new SimpleDateFormat("HH:mm:ss", Locale.ITALY).format(new Date());
        log.setText("[" + ora + "] " + s + "\n" + log.getText());
    }

    @Override
    protected void onDestroy() {
        bg.shutdownNow();
        super.onDestroy();
    }
}
