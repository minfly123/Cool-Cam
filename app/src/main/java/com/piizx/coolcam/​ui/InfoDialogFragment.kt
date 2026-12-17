package com.piizx.coolcam.ui

import android.app.Dialog
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.piizx.coolcam.R

class InfoDialogFragment : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val view = layoutInflater.inflate(R.layout.dialog_info_piizx, null)
        return MaterialAlertDialogBuilder(requireContext())
            .setView(view)
            .setPositiveButton("Tutup", null)
            .create()
    }
}
