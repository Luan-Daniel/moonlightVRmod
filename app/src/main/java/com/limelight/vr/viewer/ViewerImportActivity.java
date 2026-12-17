package com.limelight.vr.viewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.vr.VrSettings;
import com.limelight.vr.render.ViewerProfile;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/**
 * Imports a phone VR viewer's lens profile from its Cardboard QR code. Three ways in:
 * scanning the code with the camera app (the link opens this screen), choosing a picture of
 * the code, or pasting the link. Nothing is saved until the user confirms the profile.
 */
public class ViewerImportActivity extends Activity {
    private static final int REQUEST_PICK_IMAGE = 1;

    private TextView currentView;
    private TextView statusView;
    private EditText linkInput;
    private Button pickButton;
    private Button linkButton;
    private volatile boolean destroyed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.title_vr_viewer_import);
        buildUi();
        updateCurrent();

        Intent intent = getIntent();
        if (savedInstanceState == null && intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
                && intent.getData() != null) {
            String link = intent.getData().toString();
            linkInput.setText(link);
            importText(link);
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);

        currentView = new TextView(this);
        root.addView(currentView);

        TextView help = new TextView(this);
        help.setText(R.string.vr_viewer_import_help);
        help.setPadding(0, dp(12), 0, dp(12));
        root.addView(help);

        pickButton = new Button(this);
        pickButton.setText(R.string.vr_viewer_import_pick_image);
        pickButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickImage();
            }
        });
        root.addView(pickButton);

        linkInput = new EditText(this);
        linkInput.setHint(R.string.vr_viewer_import_link_hint);
        linkInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        linkInput.setSingleLine(true);
        root.addView(linkInput);

        linkButton = new Button(this);
        linkButton.setText(R.string.vr_viewer_import_link_button);
        linkButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                importText(linkInput.getText().toString());
            }
        });
        root.addView(linkButton);

        statusView = new TextView(this);
        statusView.setPadding(0, dp(12), 0, 0);
        root.addView(statusView);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
    }

    private void updateCurrent() {
        String name = VrSettings.importedViewerName(this);
        if (name == null) {
            currentView.setText(R.string.vr_viewer_import_none);
        } else {
            currentView.setText(getString(R.string.vr_viewer_import_current,
                    name.isEmpty() ? getString(R.string.vr_viewer_import_unnamed) : name));
        }
    }

    private void setBusy(boolean busy, int statusRes) {
        pickButton.setEnabled(!busy);
        linkButton.setEnabled(!busy);
        statusView.setText(statusRes == 0 ? "" : getString(statusRes));
    }

    private void pickImage() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(i, getString(R.string.vr_viewer_import_pick_image)),
                    REQUEST_PICK_IMAGE);
        } catch (ActivityNotFoundException e) {
            statusView.setText(R.string.vr_viewer_import_no_picker);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PICK_IMAGE || resultCode != RESULT_OK || data == null
                || data.getData() == null) {
            return;
        }
        final Uri image = data.getData();
        setBusy(true, R.string.vr_viewer_import_reading_image);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String text = decodeImage(image);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed) {
                            return;
                        }
                        if (text == null) {
                            setBusy(false, R.string.vr_viewer_import_no_qr);
                        } else {
                            linkInput.setText(text);
                            importText(text);
                        }
                    }
                });
            }
        }, "VR-QrImage").start();
    }

    /** Loads the picture at a size that keeps the QR readable, then looks for the code. */
    private String decodeImage(Uri image) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(image)) {
                if (in == null) {
                    return null;
                }
                BitmapFactory.decodeStream(in, null, bounds);
            }
            int longSide = Math.max(bounds.outWidth, bounds.outHeight);
            if (longSide <= 0) {
                return null;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 1;
            while (longSide / (opts.inSampleSize * 2) >= QrImageDecoder.MAX_SIDE) {
                opts.inSampleSize *= 2;
            }
            Bitmap bitmap;
            try (InputStream in = getContentResolver().openInputStream(image)) {
                if (in == null) {
                    return null;
                }
                bitmap = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bitmap == null) {
                return null;
            }
            try {
                return QrImageDecoder.decode(bitmap);
            } finally {
                bitmap.recycle();
            }
        } catch (IOException | SecurityException | OutOfMemoryError e) {
            LimeLog.warning("VR viewer import: cannot read image: " + e);
            return null;
        }
    }

    private void importText(final String text) {
        if (CardboardUri.isDirect(text)) {
            try {
                showResult(CardboardUri.resolveOffline(text));
            } catch (CardboardUri.InvalidException e) {
                showError(e.getMessage());
            }
            return;
        }
        // Short link: the profile is behind one or more redirects.
        setBusy(true, R.string.vr_viewer_import_following_link);
        new Thread(new Runnable() {
            @Override
            public void run() {
                CardboardUri.Result result = null;
                String error = null;
                try {
                    result = CardboardUri.resolve(text, CardboardUri.HTTPS);
                } catch (CardboardUri.InvalidException e) {
                    error = e.getMessage();
                } catch (IOException e) {
                    error = getString(R.string.vr_viewer_import_network_error);
                }
                final CardboardUri.Result fr = result;
                final String fe = error;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed) {
                            return;
                        }
                        if (fr != null) {
                            showResult(fr);
                        } else {
                            showError(fe);
                        }
                    }
                });
            }
        }, "VR-QrLink").start();
    }

    private void showError(String detail) {
        setBusy(false, 0);
        statusView.setText(getString(R.string.vr_viewer_import_failed, detail));
    }

    private void showResult(CardboardUri.Result result) {
        setBusy(false, 0);
        final byte[] params = result.params;
        final String name;
        final ViewerProfile profile;
        if (result.originalCardboard) {
            name = getString(R.string.vr_viewer_cardboard_v1);
            profile = ViewerProfile.cardboardV1();
        } else {
            try {
                CardboardDeviceParams parsed = CardboardDeviceParams.parse(params);
                name = parsed.displayName();
                profile = parsed.profile;
            } catch (CardboardDeviceParams.FormatException e) {
                showError(e.getMessage());
                return;
            }
        }

        String shownName = name.isEmpty() ? getString(R.string.vr_viewer_import_unnamed) : name;
        new AlertDialog.Builder(this)
                .setTitle(shownName)
                .setMessage(describe(profile))
                .setPositiveButton(R.string.vr_viewer_import_use, (dialog, which) -> {
                    VrSettings.saveImportedViewer(ViewerImportActivity.this, params, name);
                    Toast.makeText(ViewerImportActivity.this,
                            getString(R.string.vr_viewer_import_saved, shownName), Toast.LENGTH_SHORT).show();
                    setResult(RESULT_OK);
                    finish();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private String describe(ViewerProfile p) {
        StringBuilder k = new StringBuilder();
        for (float c : p.distortionCoeffs) {
            if (k.length() > 0) {
                k.append(", ");
            }
            k.append(String.format(Locale.ROOT, "%.3f", c));
        }
        return getString(R.string.vr_viewer_import_details,
                p.interLensDistance * 1000, p.screenToLensDistance * 1000, p.trayToLensDistance * 1000,
                p.fovHalfDegrees[0], p.fovHalfDegrees[1], p.fovHalfDegrees[2], p.fovHalfDegrees[3],
                k.toString(), p.verticalAlignment.name());
    }
}
