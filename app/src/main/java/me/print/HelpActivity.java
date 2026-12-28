package me.print;

import android.graphics.Color;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.card.MaterialCardView;

public class HelpActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_help);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());

        LinearLayout container = findViewById(R.id.layoutHelpCards);

        addCard(container, "1. Connecting Epson L6460 / L6390",
                "Make sure your phone and printer are on the same Wi-Fi network.\n\n"
                        + "On the Home screen, tap 'Find Printers on Wi-Fi (mDNS)'. Both EcoTank models advertise IPP printing and eSCL scanning automatically.\n\n"
                        + "If discovery doesn't find your printer (for example on a guest Wi-Fi with client isolation), check the printer screen under Wi-Fi Settings → Network Status and enter its IP address manually.");

        addCard(container, "2. Direct IPP vs Android Print Service",
                "'Print Directly (Wi-Fi IPP)' sends PDFs and photos straight to your printer on port 631 without needing the Epson Print Enabler plugin.\n\n"
                        + "If you ever hit a format or driver issue, tap 'Print via Android Print Service' as a fallback.");

        addCard(container, "3. Scanning (Flatbed & ADF)",
                "Both the Epson L6460 and L6390 support driverless eSCL (AirScan) scanning.\n\n"
                        + "• Flatbed (Glass): best for single pages, ID cards, or thick items.\n"
                        + "• ADF (Document Feeder): place originals face-up in the top tray.\n\n"
                        + "Tip: Use 150 DPI for fast drafts, 300 DPI for crisp documents, or 600 DPI for archival scans.");

        addCard(container, "4. Document Capture",
                "Use 'Document Capture' to snap a photo of a receipt, note, or form with your phone camera. You can rotate 90°, toggle high-contrast Black & White, export as a clean A4 PDF, or print right away.");

        addCard(container, "5. Ink Levels & Maintenance",
                "The Ink & Settings screen queries live EcoTank ink tank levels and printer status via IPP.\n\n"
                        + "You can print a CMYK Nozzle Check sheet directly from the app. For Head Cleaning or firmware updates, tap 'Open Printer Web Config' to access your printer's built-in admin page.");

        addCard(container, "6. Word / Excel / PowerPoint files",
                "Open .docx, .xlsx, or .pptx files in Google Docs, Microsoft 365, or WPS Office, then use Share → My Epson Print (or Export as PDF) for accurate formatting.");
    }

    private void addCard(LinearLayout parent, String title, String body) {
        float d = getResources().getDisplayMetrics().density;
        MaterialCardView card = new MaterialCardView(this);
        card.setRadius(14 * d);
        card.setCardElevation(1.5f * d);
        card.setCardBackgroundColor(Color.WHITE);
        card.setStrokeColor(Color.parseColor("#E2E7EF"));
        card.setStrokeWidth((int) d);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = (int) (12 * d);
        card.setLayoutParams(clp);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * d);
        inner.setPadding(pad, pad, pad, pad);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(15f);
        t.setTextColor(Color.parseColor("#003399"));
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        inner.addView(t);

        TextView b = new TextView(this);
        b.setText(body);
        b.setTextSize(13f);
        b.setTextColor(Color.parseColor("#1A1F2B"));
        b.setLineSpacing(4 * d, 1f);
        b.setPadding(0, (int) (8 * d), 0, 0);
        inner.addView(b);

        card.addView(inner);
        parent.addView(card);
    }
}
