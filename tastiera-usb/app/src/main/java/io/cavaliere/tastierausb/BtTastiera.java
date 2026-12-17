package io.cavaliere.tastierausb;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/**
 * Fa comparire il tablet come tastiera Bluetooth (profilo HID Device, Android 9+).
 * Non serve il root: l'API BluetoothHidDevice e' pubblica.
 *
 * Tutti i callback arrivano sul thread principale.
 */
@SuppressLint("MissingPermission") // i permessi li chiede MainActivity prima di chiamare avvia()
final class BtTastiera {

    interface Ascolto {
        void log(String messaggio);
        void stato(boolean registrata, BluetoothDevice connesso);
    }

    private static final int REPORT_ID = 1;

    /** Tastiera standard con Report ID 1: modificatori, riservato, 6 tasti; LED in uscita. */
    private static final byte[] REPORT_DESC = bytes(
        0x05, 0x01, 0x09, 0x06, 0xa1, 0x01, 0x85, REPORT_ID,
        0x05, 0x07, 0x19, 0xe0, 0x29, 0xe7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
        0x95, 0x01, 0x75, 0x08, 0x81, 0x03,
        0x95, 0x05, 0x75, 0x01, 0x05, 0x08, 0x19, 0x01, 0x29, 0x05, 0x91, 0x02,
        0x95, 0x01, 0x75, 0x03, 0x91, 0x03,
        0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00,
        0xc0);

    private final Context ctx;
    private final Ascolto ascolto;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private BluetoothAdapter adapter;
    private BluetoothHidDevice hid;
    private boolean registrata;
    private BluetoothDevice connesso;
    /** Tasto da inviare appena il PC si ricollega: {modifier, usage}. */
    private int[] inAttesa;

    BtTastiera(Context ctx, Ascolto ascolto) {
        this.ctx = ctx.getApplicationContext();
        this.ascolto = ascolto;
    }

    void avvia() {
        BluetoothManager bm = ctx.getSystemService(BluetoothManager.class);
        adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null) { ascolto.log("ERRORE: questo dispositivo non ha il Bluetooth"); return; }
        if (!adapter.isEnabled()) { ascolto.log("ERRORE: accendi il Bluetooth e riapri l'app"); return; }
        boolean ok = adapter.getProfileProxy(ctx, new BluetoothProfile.ServiceListener() {
            @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
                hid = (BluetoothHidDevice) proxy;
                registra();
            }
            @Override public void onServiceDisconnected(int profile) {
                hid = null;
                registrata = false;
                connesso = null;
                ascolto.log("Servizio HID Bluetooth chiuso dal sistema");
                notifica();
            }
        }, BluetoothProfile.HID_DEVICE);
        if (!ok) ascolto.log("ERRORE: il sistema non offre il profilo HID Device");
    }

    /**
     * Android registra la tastiera solo se l'app e' in primo piano:
     * MainActivity lo richiama in onResume finche' non riesce.
     */
    void registraSeServe() {
        if (hid != null && !registrata) registra();
    }

    private void registra() {
        BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(
            "Tastiera tablet", "Tastiera Bluetooth per svegliare il PC", "Cavaliere",
            BluetoothHidDevice.SUBCLASS1_KEYBOARD, REPORT_DESC);
        boolean ok = hid.registerApp(sdp, null, null, ui::post, new BluetoothHidDevice.Callback() {
            @Override public void onAppStatusChanged(BluetoothDevice plugged, boolean reg) {
                registrata = reg;
                ascolto.log(reg ? "Tastiera registrata: ora il PC puo' vederla" : "Tastiera non piu' registrata");
                notifica();
            }
            @Override public void onConnectionStateChanged(BluetoothDevice device, int state) {
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    connesso = device;
                    ascolto.log("Collegata a " + nome(device));
                    if (inAttesa != null) { int[] t = inAttesa; inAttesa = null; invia(t[0], t[1]); }
                } else if (state == BluetoothProfile.STATE_DISCONNECTED && device.equals(connesso)) {
                    connesso = null;
                    ascolto.log("Scollegata da " + nome(device));
                }
                notifica();
            }
            @Override public void onGetReport(BluetoothDevice device, byte type, byte id, int bufferSize) {
                hid.replyReport(device, type, id, new byte[8]);
            }
            @Override public void onSetReport(BluetoothDevice device, byte type, byte id, byte[] data) {
                hid.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS);
            }
        });
        if (!ok) ascolto.log("Registrazione non riuscita: sblocca il tablet e tieni l'app in primo piano"
            + " (se continua, un'altra app usa gia' il profilo tastiera)");
    }

    /** Dispositivi gia' abbinati, tra cui scegliere il PC. */
    List<BluetoothDevice> abbinati() {
        return adapter == null ? new ArrayList<>() : new ArrayList<>(adapter.getBondedDevices());
    }

    BluetoothDevice dispositivo(String indirizzo) {
        return adapter == null || indirizzo == null || !BluetoothAdapter.checkBluetoothAddress(indirizzo)
            ? null : adapter.getRemoteDevice(indirizzo);
    }

    void connetti(BluetoothDevice pc) {
        if (hid == null || !registrata) { ascolto.log("ERRORE: tastiera non ancora registrata"); return; }
        ascolto.log("Collego " + nome(pc) + "...");
        if (!hid.connect(pc)) ascolto.log("ERRORE: collegamento rifiutato");
    }

    /** Preme e rilascia un tasto; se il PC non e' collegato prima lo ricollega (serve per svegliarlo). */
    /** Restituisce l'esito (anche per i comandi remoti); da chiamare sul thread principale. */
    String premi(int modifier, int key, BluetoothDevice pc) {
        if (hid == null || !registrata) return esito("ERRORE: tastiera non registrata (app non in primo piano?)");
        if (connesso != null) return invia(modifier, key);
        if (pc == null) return esito("ERRORE: scegli prima il PC");
        inAttesa = new int[]{modifier, key};
        connetti(pc);
        return "PC non collegato: lo ricollego e invio il tasto appena risponde";
    }

    String descriviStato() {
        return !registrata ? "Tastiera non registrata (app non in primo piano?)"
            : connesso == null ? "Pronta, PC non collegato (si ricollega al primo tasto)"
            : "Pronta, collegata a " + nome(connesso);
    }

    private String invia(int modifier, int key) {
        BluetoothDevice d = connesso;
        boolean ok = hid.sendReport(d, REPORT_ID, bytes(modifier, 0, key, 0, 0, 0, 0, 0));
        ui.postDelayed(() -> {
            if (hid != null) hid.sendReport(d, REPORT_ID, new byte[8]);
        }, 80);
        return esito(ok ? "Tasto inviato a " + nome(d) : "ERRORE: invio fallito");
    }

    private String esito(String s) {
        ascolto.log(s);
        return s;
    }

    void ferma() {
        if (hid != null) {
            hid.unregisterApp();
            adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid);
            hid = null;
        }
    }

    static String nome(BluetoothDevice d) {
        String n = d.getName();
        return (n == null ? "?" : n) + " (" + d.getAddress() + ")";
    }

    private void notifica() { ascolto.stato(registrata, connesso); }

    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) b[i] = (byte) v[i];
        return b;
    }
}
