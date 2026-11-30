package com.chempair.agent.camera

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.content.FileProvider
import java.io.File

/**
 * Invokes Android's system camera app (MediaStore.ACTION_IMAGE_CAPTURE).
 * Allows operators on any Android handset (from baseline Nokia X6 to devices with
 * dedicated macro / telephoto lenses) to capture crisp close-up bottle labels via
 * the native OEM camera stack when third-party Camera2 HAL lens switching is restricted.
 */
object MacroCaptureHelper {
    const val PROVIDER_AUTHORITY_SUFFIX = ".fileprovider"

    fun createCaptureOutput(context: Context, prefix: String = "native_macro"): Pair<File, Uri> {
        val dir = File(context.cacheDir, "captures").apply { mkdirs() }
        val file = File(dir, "${prefix}_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}$PROVIDER_AUTHORITY_SUFFIX",
            file,
        )
        return file to uri
    }

    fun uriForFile(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}$PROVIDER_AUTHORITY_SUFFIX", file)
}

class NativeCameraCaptureContract : ActivityResultContract<Uri, Boolean>() {
    override fun createIntent(context: Context, input: Uri): Intent =
        Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, input)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
        resultCode == Activity.RESULT_OK
}
