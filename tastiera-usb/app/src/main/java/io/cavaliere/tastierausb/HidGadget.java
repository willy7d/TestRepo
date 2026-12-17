package io.cavaliere.tastierausb;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/**
 * Trasforma il tablet in una tastiera USB (HID) aggiungendo una funzione "hid"
 * al gadget USB del kernel (configfs). Serve il root: Android non permette
 * a un'app normale di cambiare il modo in cui il dispositivo si presenta al PC.
 */
final class HidGadget {

    /** Descrittore standard di tastiera "boot" (8 byte per report). */
    private static final int[] REPORT_DESC = {
        0x05, 0x01, 0x09, 0x06, 0xa1, 0x01, 0x05, 0x07, 0x19, 0xe0, 0x29, 0xe7,
        0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02, 0x95, 0x01,
        0x75, 0x08, 0x81, 0x03, 0x95, 0x05, 0x75, 0x01, 0x05, 0x08, 0x19, 0x01,
        0x29, 0x05, 0x91, 0x02, 0x95, 0x01, 0x75, 0x03, 0x91, 0x03, 0x95, 0x06,
        0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x05, 0x07, 0x19, 0x00, 0x29, 0x65,
        0x81, 0x00, 0xc0
    };

    private static final String FUNC = "hid.tastiera";

    private static String octal(int[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (int b : bytes) sb.append(String.format("\\%03o", b & 0xff));
        return sb.toString();
    }

    private static final String COMMON =
        "CFG=$(mount | grep -m1 configfs | awk '{print $3}')\n"
        + "if [ -z \"$CFG\" ]; then mkdir -p /config; mount -t configfs none /config; CFG=/config; fi\n"
        + "G=$CFG/usb_gadget/g1\n"
        + "if [ ! -d \"$G\" ]; then G=$(ls -d $CFG/usb_gadget/*/ 2>/dev/null | head -1); G=${G%/}; fi\n"
        + "if [ -z \"$G\" ] || [ ! -d \"$G\" ]; then echo 'ERRORE: gadget USB configfs non trovato (kernel senza configfs?)'; exit 2; fi\n"
        + "F=$G/functions/" + FUNC + "\n"
        + "C=$(ls -d $G/configs/*/ | head -1)\n"
        + "UDC=$(cat $G/UDC)\n"
        + "[ -z \"$UDC\" ] && UDC=$(getprop sys.usb.controller)\n"
        + "[ -z \"$UDC\" ] && UDC=$(ls /sys/class/udc | head -1)\n";

    /** Crea la funzione HID (se manca), la collega e riattiva il gadget. */
    static String enable() {
        String script = COMMON
            + "if [ ! -d \"$F\" ]; then\n"
            + "  mkdir \"$F\" || { echo 'ERRORE: il kernel non ha la funzione HID (CONFIG_USB_CONFIGFS_F_HID)'; exit 3; }\n"
            + "  echo 1 > $F/protocol; echo 1 > $F/subclass; echo 8 > $F/report_length\n"
            + "  printf '" + octal(REPORT_DESC) + "' > $F/report_desc\n"
            + "fi\n"
            + "if [ ! -e \"${C}" + FUNC + "\" ]; then\n"
            + "  echo '' > $G/UDC\n"
            + "  ln -s $F ${C}" + FUNC + "\n"
            // 0xA0 = alimentato dal bus + remote wakeup: serve per svegliare il PC in sospensione
            + "  echo 0xA0 > ${C}bmAttributes 2>/dev/null\n"
            + "  echo $UDC > $G/UDC\n"
            + "  sleep 2\n"
            + "fi\n"
            + "echo \"Gadget: $G  UDC: $UDC  bmAttributes: $(cat ${C}bmAttributes 2>/dev/null)\"\n"
            + "D=$(ls /dev/hidg* 2>/dev/null | tail -1)\n"
            + "if [ -z \"$D\" ]; then echo 'ERRORE: /dev/hidg* non comparso'; exit 4; fi\n"
            + "chmod 666 $D\n"
            + "echo \"OK: tastiera attiva su $D\"\n";
        return runRoot(script);
    }

    /** Preme e rilascia un tasto: modifier = byte dei modificatori, key = usage HID. */
    static String press(int modifier, int key) {
        int[] down = {modifier, 0, key, 0, 0, 0, 0, 0};
        int[] up = {0, 0, 0, 0, 0, 0, 0, 0};
        String script =
            "D=$(ls /dev/hidg* 2>/dev/null | tail -1)\n"
            + "if [ -z \"$D\" ]; then echo 'ERRORE: tastiera non attiva, premi prima Attiva'; exit 4; fi\n"
            + "printf '" + octal(down) + "' > $D || { echo 'ERRORE: scrittura fallita (cavo scollegato o PC non in ascolto?)'; exit 5; }\n"
            + "sleep 0.1\n"
            + "printf '" + octal(up) + "' > $D\n"
            + "echo \"OK: tasto inviato su $D\"\n";
        return runRoot(script);
    }

    /** Toglie la funzione HID e ripristina il gadget com'era. */
    static String disable() {
        String script = COMMON
            + "if [ -e \"${C}" + FUNC + "\" ]; then\n"
            + "  echo '' > $G/UDC\n"
            + "  rm ${C}" + FUNC + "\n"
            + "  echo $UDC > $G/UDC\n"
            + "fi\n"
            + "[ -d \"$F\" ] && rmdir $F 2>/dev/null\n"
            + "echo 'OK: tastiera disattivata'\n";
        return runRoot(script);
    }

    private static String runRoot(String script) {
        try {
            Process p = new ProcessBuilder("su").redirectErrorStream(true).start();
            try (OutputStreamWriter w = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8)) {
                w.write("(\n" + script + ") 2>&1\nexit\n");
            }
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) out.append(line).append('\n');
            }
            int code = p.waitFor();
            if (code != 0 && out.length() == 0) out.append("ERRORE: root negato o non disponibile (codice ").append(code).append(")\n");
            return out.toString().trim();
        } catch (Exception e) {
            return "ERRORE: root non disponibile (" + e.getMessage() + ")";
        }
    }

    private HidGadget() {}
}
