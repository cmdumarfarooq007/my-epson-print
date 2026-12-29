package me.print.ui;

import android.app.Activity;
import android.content.Intent;
import android.provider.Settings;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * Converts technical HTTP/IPP/TLS error strings into warm, plain English messages
 * with a small "Details" button for raw diagnostic text.
 */
public class FriendlyError {

    public static class Described {
        public final String title;
        public final String message;
        public final String rawDetails;

        public Described(String title, String message, String rawDetails) {
            this.title = title;
            this.message = message;
            this.rawDetails = rawDetails == null ? "" : rawDetails;
        }
    }

    public static Described describe(String rawError) {
        String r = rawError == null ? "" : rawError;
        String lower = r.toLowerCase();

        if (lower.contains("certificate mismatch") || lower.contains("cert")) {
            return new Described(
                    "Printer Security Update Needed",
                    "This printer's security certificate changed (often after a printer update). Tap Reset Pin in Manage Saved Printers and try again.",
                    r);
        }
        if (lower.contains("409") || lower.contains("busy") || lower.contains("0x507")) {
            return new Described(
                    "Printer Is Busy",
                    "The printer is finishing another job or waking up. Please wait a moment and try again.",
                    r);
        }
        if (lower.contains("0x40a") || lower.contains("format not supported")) {
            return new Described(
                    "Cannot Print Directly",
                    "This printer prefers a different file format. Tap Use System Print to print cleanly through Android.",
                    r);
        }
        if (lower.contains("0x40b") || lower.contains("option not supported")) {
            return new Described(
                    "Option Not Supported",
                    "One of the print settings (like paper type or 2-sided) isn't supported by this printer. Try turning that option off.",
                    r);
        }
        if (lower.contains("404") || lower.contains("not reachable")) {
            return new Described(
                    "Cannot Reach Scanner",
                    "Check that the printer is turned on and your phone is connected to the printer's Wi-Fi.",
                    r);
        }
        if (lower.contains("failed to connect") || lower.contains("timeout")
                || lower.contains("unreachable") || lower.contains("enetunreach")
                || lower.contains("ehostunreach")) {
            return new Described(
                    "Printer Not Connected",
                    "Make sure the printer is turned on and your phone is connected to the same Wi-Fi network.",
                    r);
        }
        if (lower.contains("canceled") || lower.contains("cancelled")) {
            return new Described("Stopped", "The job was canceled.", r);
        }
        return new Described(
                "Could Not Finish",
                "Something interrupted communication with the printer. Please check the printer screen and try again.",
                r);
    }

    public static void show(Activity activity, String rawError,
                            String actionLabel, Runnable onAction) {
        if (activity == null || activity.isFinishing()) return;
        Described d = describe(rawError);

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity)
                .setTitle(d.title)
                .setMessage(d.message)
                .setNegativeButton("Close", null);

        if (actionLabel != null && onAction != null) {
            builder.setPositiveButton(actionLabel, (dlg, w) -> onAction.run());
        } else if (d.title.equals("Printer Not Connected") || d.title.equals("Cannot Reach Scanner")) {
            builder.setPositiveButton("Open Wi-Fi Settings", (dlg, w) -> {
                try {
                    activity.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
                } catch (Exception ignored) {}
            });
        }

        if (!d.rawDetails.isEmpty()) {
            builder.setNeutralButton("Details", (dlg, w) ->
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle("Technical Details")
                            .setMessage(d.rawDetails)
                            .setPositiveButton("OK", null)
                            .show());
        }

        builder.show();
    }
}
