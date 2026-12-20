package com.example.samplestickerapp;

import android.content.DialogInterface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Asks for the name of a pack; OK only works once there is one. */
final class PackNameDialog {

    interface OnNameChosenListener {
        void onNameChosen(String name);
    }

    private PackNameDialog() {
    }

    static void show(@NonNull BaseActivity activity, @StringRes int title, @NonNull String currentName, @NonNull OnNameChosenListener listener) {
        final View view = activity.getLayoutInflater().inflate(R.layout.dialog_pack_name, null);
        final EditText input = view.findViewById(R.id.pack_name_input);
        final AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setView(view)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, which) -> listener.onNameChosen(input.getText().toString()))
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dialog.show();
        final Button ok = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        ok.setEnabled(!currentName.trim().isEmpty());
        input.setText(currentName);
        input.setSelection(input.length());
        input.requestFocus();
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable text) {
                ok.setEnabled(!text.toString().trim().isEmpty());
            }
        });
    }
}
