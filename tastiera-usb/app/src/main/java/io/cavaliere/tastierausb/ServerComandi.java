package io.cavaliere.tastierausb;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Piccolo server HTTP per comandare la tastiera da remoto.
 *
 *   GET /premi?token=...&tasto=shift   preme il tasto (shift, spazio, invio, esc, f15)
 *   GET /stato?token=...               dice se la tastiera e' pronta e a chi e' collegata
 *
 * Il token si puo' passare anche come header "Authorization: Bearer ...".
 * Una richiesta alla volta: bastano e avanzano per un pulsante.
 */
final class ServerComandi {

    static final int PORTA = 8765;

    interface Gestore {
        /** Chiamato dal thread del server; deve restituire il testo della risposta. */
        String premi(String tasto);
        String stato();
        void log(String messaggio);
    }

    private final String token;
    private final Gestore gestore;
    private volatile ServerSocket ss;

    ServerComandi(String token, Gestore gestore) {
        this.token = token;
        this.gestore = gestore;
    }

    void avvia() {
        Thread t = new Thread(this::ciclo, "server-comandi");
        t.setDaemon(true);
        t.start();
    }

    void ferma() {
        ServerSocket s = ss;
        ss = null;
        try { if (s != null) s.close(); } catch (Exception ignored) { }
    }

    private void ciclo() {
        try {
            ServerSocket s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(PORTA));
            ss = s;
            gestore.log("Comandi remoti attivi sulla porta " + PORTA);
            while (ss != null) {
                try (Socket c = s.accept()) {
                    c.setSoTimeout(5000);
                    gestisci(c);
                } catch (Exception e) {
                    if (ss != null) gestore.log("Server: " + e.getMessage());
                }
            }
        } catch (Exception e) {
            if (ss != null || e.getMessage() == null || !e.getMessage().contains("closed")) {
                gestore.log("ERRORE server comandi: " + e.getMessage());
            }
        }
    }

    private void gestisci(Socket c) throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
        String riga = in.readLine();
        if (riga == null) return;
        String auth = null;
        for (String h; (h = in.readLine()) != null && !h.isEmpty(); ) {
            if (h.regionMatches(true, 0, "Authorization:", 0, 14)) auth = h.substring(14).trim();
        }
        String[] parti = riga.split(" ");
        if (parti.length < 2) { rispondi(c, 400, "Richiesta non valida"); return; }
        String metodo = parti[0];
        String target = parti[1];
        String percorso = target;
        Map<String, String> q = new HashMap<>();
        int i = target.indexOf('?');
        if (i >= 0) {
            percorso = target.substring(0, i);
            for (String kv : target.substring(i + 1).split("&")) {
                int e = kv.indexOf('=');
                if (e > 0) q.put(dec(kv.substring(0, e)), dec(kv.substring(e + 1)));
            }
        }
        if (!metodo.equals("GET") && !metodo.equals("POST")) { rispondi(c, 405, "Usa GET o POST"); return; }

        String dato = q.get("token");
        if (dato == null && auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) dato = auth.substring(7).trim();
        if (!tokenOk(dato)) {
            gestore.log("Comando remoto rifiutato (token errato) da " + c.getInetAddress().getHostAddress());
            Thread.sleep(1000); // rallenta chi prova a indovinare
            rispondi(c, 401, "Token mancante o errato");
            return;
        }

        switch (percorso) {
            case "/premi": {
                String tasto = q.containsKey("tasto") ? q.get("tasto") : "shift";
                gestore.log("> Comando remoto da " + c.getInetAddress().getHostAddress() + ": premi " + tasto);
                String r = gestore.premi(tasto);
                rispondi(c, r.startsWith("ERRORE") ? 409 : 200, r);
                break;
            }
            case "/stato":
                rispondi(c, 200, gestore.stato());
                break;
            default:
                rispondi(c, 404, "Comandi: /premi?tasto=shift|spazio|invio|esc|f15  /stato");
        }
    }

    private boolean tokenOk(String dato) {
        if (dato == null) return false;
        return MessageDigest.isEqual(dato.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }

    private static void rispondi(Socket c, int codice, String testo) throws Exception {
        byte[] corpo = (testo + "\n").getBytes(StandardCharsets.UTF_8);
        String stato = codice == 200 ? "OK" : codice == 401 ? "Unauthorized" : codice == 404 ? "Not Found"
            : codice == 405 ? "Method Not Allowed" : codice == 409 ? "Conflict" : "Bad Request";
        String testa = "HTTP/1.1 " + codice + " " + stato + "\r\n"
            + "Content-Type: text/plain; charset=utf-8\r\n"
            + "Content-Length: " + corpo.length + "\r\n"
            + "Cache-Control: no-store\r\n"
            + "Connection: close\r\n\r\n";
        OutputStream out = c.getOutputStream();
        out.write(testa.getBytes(StandardCharsets.US_ASCII));
        out.write(corpo);
        out.flush();
    }

    private static String dec(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    /** Indirizzi IPv4 del tablet (Wi-Fi, Tailscale...), per mostrare l'URL da usare. */
    static List<String> indirizzi() {
        List<String> r = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address) r.add(a.getHostAddress());
                }
            }
        } catch (Exception ignored) { }
        return r;
    }
}
