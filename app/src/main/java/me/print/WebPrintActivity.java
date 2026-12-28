package me.print;

import android.content.Context;
import android.os.Bundle;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;

public class WebPrintActivity extends AppCompatActivity {
    private EditText edtUrl;
    private WebView webView;
    private ProgressBar progressBar;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_web_print);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());

        edtUrl = findViewById(R.id.edtUrl);
        webView = findViewById(R.id.webView);
        progressBar = findViewById(R.id.webProgress);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                edtUrl.setText(url);
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progressBar.setVisibility(newProgress < 100 ? View.VISIBLE : View.GONE);
                progressBar.setProgress(newProgress);
            }
        });

        findViewById(R.id.btnGo).setOnClickListener(v -> navigate());
        edtUrl.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO ||
                    (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                navigate();
                return true;
            }
            return false;
        });

        findViewById(R.id.btnWebBack).setOnClickListener(v -> {
            if (webView.canGoBack()) webView.goBack();
            else finish();
        });

        findViewById(R.id.btnPrintWeb).setOnClickListener(v -> printWebPage());

        String startUrl = getIntent().getStringExtra("url");
        if (startUrl == null || startUrl.trim().isEmpty()) {
            startUrl = "https://www.google.com";
        }
        edtUrl.setText(startUrl);
        webView.loadUrl(startUrl);
    }

    private void navigate() {
        String raw = edtUrl.getText().toString().trim();
        if (raw.isEmpty()) return;
        if (!raw.startsWith("http://") && !raw.startsWith("https://")) {
            raw = "https://" + raw;
        }
        webView.loadUrl(raw);
    }

    private void printWebPage() {
        PrintManager pm = (PrintManager) getSystemService(Context.PRINT_SERVICE);
        if (pm == null) {
            Toast.makeText(this, "Print service unavailable", Toast.LENGTH_SHORT).show();
            return;
        }
        String title = webView.getTitle();
        String jobName = (title == null || title.isEmpty()) ? "Web Page" : title;
        PrintDocumentAdapter adapter = webView.createPrintDocumentAdapter(jobName);
        pm.print(jobName, adapter, new PrintAttributes.Builder().build());
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }
}
