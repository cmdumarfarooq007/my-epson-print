package me.print.print;

import android.content.Context;
import android.net.Uri;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Unlocks password-protected PDFs (e.g., Aadhaar cards, bank statements) into a
 * temporary cache file so Android's PdfRenderer and IPP printing work seamlessly.
 */
public final class PdfPasswordHelper {

    public static class WrongPasswordException extends Exception {
        public WrongPasswordException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private PdfPasswordHelper() {}

    public static boolean isPasswordException(Throwable t) {
        if (t == null) return false;
        if (t instanceof SecurityException) return true;
        String msg = t.getMessage();
        return msg != null && msg.toLowerCase().contains("password");
    }

    /**
     * Decrypts a locked PDF using {@code password} and writes an unlocked copy into app cache.
     * The original file is never modified. Caller should delete the returned file when done.
     */
    public static File unlockToTempFile(Context context, Uri sourceUri, String password) throws Exception {
        PDFBoxResourceLoader.init(context.getApplicationContext());
        InputStream in = context.getContentResolver().openInputStream(sourceUri);
        if (in == null) {
            throw new IllegalStateException("Could not open PDF file.");
        }
        PDDocument doc = null;
        File outFile = new File(context.getCacheDir(), "unlocked_pdf_" + System.nanoTime() + ".pdf");
        try {
            doc = PDDocument.load(in, password == null ? "" : password);
            doc.setAllSecurityToBeRemoved(true);
            try (FileOutputStream out = new FileOutputStream(outFile)) {
                doc.save(out);
            }
            return outFile;
        } catch (InvalidPasswordException e) {
            deleteQuietly(outFile);
            throw new WrongPasswordException("Incorrect password", e);
        } catch (Exception e) {
            deleteQuietly(outFile);
            throw e;
        } finally {
            try { in.close(); } catch (Exception ignored) {}
            if (doc != null) {
                try { doc.close(); } catch (Exception ignored) {}
            }
        }
    }

    public static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            try {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            } catch (Exception ignored) {}
        }
    }
}
