package app.blitzfiles.compare;

import android.app.UiAutomation;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.IOException;
import java.io.InputStream;

/**
 * One screenrecord run, started and stopped through the shell. The file is never opened here:
 * run.sh's Mac side pulls it, reads one rectangle of it and deletes it.
 */
final class Recording {
    /** As in screen.py. */
    static final String PATH = "/data/local/tmp/blitz-compare-rec.mp4";
    /** High enough that a row looks the same in the frame it arrives in as later. */
    private static final int BIT_RATE = 40_000_000;
    /** Only a safety net: the run stops the recording itself. */
    private static final int TIME_LIMIT_S = 30;
    /** screenrecord's start-up. The analysis fails the run if this was too short. */
    private static final long LEAD_MS = 1_000;

    private final UiAutomation ua;
    private final InputStream output;
    private final String pid;

    private Recording(UiAutomation ua, InputStream output, String pid) {
        this.ua = ua;
        this.output = output;
        this.pid = pid;
    }

    /** Null if a recording is already running (its owner's) or ours did not start. */
    static Recording start(UiAutomation ua) throws IOException {
        if (!pidof(ua).isEmpty()) return null;
        InputStream output = stream(ua, "screenrecord --bit-rate " + BIT_RATE
                + " --time-limit " + TIME_LIMIT_S + " " + PATH);
        SystemClock.sleep(LEAD_MS);
        String pid = pidof(ua);
        if (pid.isEmpty()) {
            output.close();
            return null;
        }
        return new Recording(ua, output, pid);
    }

    /** Stops it and waits until the file is complete: the frame times are written last. */
    void stop() throws IOException {
        read(stream(ua, "kill -2 " + pid));
        read(output);
    }

    private static String pidof(UiAutomation ua) throws IOException {
        return read(stream(ua, "pidof screenrecord")).trim();
    }

    private static InputStream stream(UiAutomation ua, String command) {
        return new ParcelFileDescriptor.AutoCloseInputStream(ua.executeShellCommand(command));
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream closing = in) {
            return Bench.read(closing);
        }
    }
}
