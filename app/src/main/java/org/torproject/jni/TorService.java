package org.torproject.jni;

/**
 * Bindeglied zu libtor.so (Guardian Project, tor-android). Klassenname, Felder und Methoden sind durch
 * die native Bibliothek vorgegeben; Tor läuft im eigenen Prozess der App, kein Android-Service.
 */
public final class TorService {
    static {
        System.loadLibrary("tor");
    }

    @SuppressWarnings({"FieldMayBeFinal", "unused"})
    private long torConfiguration = -1;
    @SuppressWarnings({"FieldMayBeFinal", "unused"})
    private int torControlFd = -1;

    private native boolean createTorConfiguration();

    private native void mainConfigurationFree();

    private native boolean mainConfigurationSetCommandLine(String[] args);

    private native int runMain();

    /** Läuft, bis Tor sich beendet. */
    public int run(String[] args) {
        if (!createTorConfiguration()) {
            throw new IllegalStateException("Tor-Konfiguration nicht möglich");
        }
        try {
            if (!mainConfigurationSetCommandLine(args)) {
                throw new IllegalStateException("Tor lehnt die Einstellungen ab");
            }
            return runMain();
        } finally {
            mainConfigurationFree();
        }
    }
}
