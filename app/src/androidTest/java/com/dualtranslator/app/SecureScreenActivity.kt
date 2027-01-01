package com.dualtranslator.app

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import android.widget.TextView

class SecureScreenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(TextView(this).apply { text = "包邮 ¥128"; textSize = 40f })
    }
}
