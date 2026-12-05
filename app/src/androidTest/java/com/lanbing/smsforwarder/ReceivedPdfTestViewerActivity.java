package com.lanbing.smsforwarder;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;
import android.provider.DocumentsContract;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/** Platform-only viewer in the separate test APK: verifies the cross-app content grant. */
public class ReceivedPdfTestViewerActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        boolean valid = false;
        try (InputStream input = getContentResolver().openInputStream(getIntent().getData())) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int size;
            while ((size = input.read(buffer)) != -1 && output.size() < 100000) output.write(buffer, 0, size);
            valid = "application/pdf".equals(getIntent().getType()) && output.toString("UTF-8").contains("iForwarder-Received-PDF-Fixture");
        } catch (Exception ignored) { }
        boolean protectedRoot = false;
        try {
            String authority = getIntent().getData().getAuthority().replace(".localsend.files", ".localsend.documents");
            getContentResolver().query(DocumentsContract.buildRootsUri(authority), null, null, null, null);
        } catch (SecurityException expected) { protectedRoot = true; }
        valid = valid && protectedRoot;
        TextView view = new TextView(this);
        view.setText(valid ? "iForwarder PDF 直接打开验证通过" : "文件验证失败");
        view.setTextSize(22f);
        setContentView(view);
    }
}
