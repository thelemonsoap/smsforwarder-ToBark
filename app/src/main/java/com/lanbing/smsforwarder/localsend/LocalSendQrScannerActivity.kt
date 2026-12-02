package com.lanbing.smsforwarder.localsend

import android.os.Bundle
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.lanbing.smsforwarder.R

/** Offline scanner; CaptureActivity owns and releases the camera with the Activity lifecycle. */
class LocalSendQrScannerActivity : CaptureActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK
    }
    override fun initializeContent(): DecoratedBarcodeView {
        setContentView(R.layout.localsend_qr_scanner)
        findViewById<android.view.View>(R.id.localsend_scan_back).setOnClickListener { finish() }
        return findViewById(R.id.zxing_barcode_scanner)
    }
}
