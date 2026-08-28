package eu.dumbdroid.bugreportuploader;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;

public class BugreportUploadActivity extends Activity {
    private static final String STATE_EMAIL = "email";
    private static final String STATE_ISSUE = "issue";
    private static final String STATE_CONSENT = "consent";
    private static final String STATE_UPLOAD_STARTED = "upload_started";

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context context, Intent intent) {
            final String action = intent.getAction();
            if (BugreportUploadService.ACTION_STATUS.equals(action)) {
                showStatus(intent.getStringExtra(BugreportUploadService.EXTRA_MESSAGE));
                return;
            }
            if (!BugreportUploadService.ACTION_RESULT.equals(action)) {
                return;
            }

            final boolean success = intent.getBooleanExtra(BugreportUploadService.EXTRA_SUCCESS,
                    false);
            final String message = intent.getStringExtra(BugreportUploadService.EXTRA_MESSAGE);
            mUploadStarted = false;
            setUploadingUi(false);
            showStatus(message);
            if (success) {
                Toast.makeText(BugreportUploadActivity.this, message, Toast.LENGTH_LONG).show();
                finish();
            }
        }
    };

    private ArrayList<Uri> mAttachments;
    private CheckBox mConsentCheck;
    private EditText mEmailInput;
    private EditText mIssueInput;
    private Button mSendButton;
    private ProgressBar mProgressBar;
    private TextView mStatusView;
    private boolean mUploadStarted;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_bugreport_upload);

        mIssueInput = findViewById(R.id.issue_input);
        mEmailInput = findViewById(R.id.email_input);
        mConsentCheck = findViewById(R.id.consent_check);
        mSendButton = findViewById(R.id.send_button);
        mProgressBar = findViewById(R.id.progress);
        mStatusView = findViewById(R.id.status);
        mSendButton.setOnClickListener(v -> startUpload());
        mAttachments = extractAttachments(getIntent());

        if (savedInstanceState == null) {
            mUploadStarted = false;
        } else {
            mUploadStarted = savedInstanceState.getBoolean(STATE_UPLOAD_STARTED);
            mIssueInput.setText(savedInstanceState.getString(STATE_ISSUE, ""));
            mEmailInput.setText(savedInstanceState.getString(STATE_EMAIL, ""));
            mConsentCheck.setChecked(savedInstanceState.getBoolean(STATE_CONSENT));
        }
        mConsentCheck.setOnCheckedChangeListener((buttonView, isChecked) ->
                updateSendButtonState());

        if (mAttachments.isEmpty()) {
            setInputsEnabled(false);
            updateSendButtonState();
            showStatus(getString(R.string.upload_error_missing_attachments));
        } else {
            setUploadingUi(mUploadStarted);
            if (mUploadStarted) {
                showStatus(getString(R.string.upload_status_preparing));
            }
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        final IntentFilter filter = new IntentFilter();
        filter.addAction(BugreportUploadService.ACTION_STATUS);
        filter.addAction(BugreportUploadService.ACTION_RESULT);
        registerReceiver(mReceiver, filter, RECEIVER_NOT_EXPORTED);
    }

    @Override
    protected void onStop() {
        unregisterReceiver(mReceiver);
        super.onStop();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (mUploadStarted) {
            return;
        }
        mAttachments = extractAttachments(intent);
        mConsentCheck.setChecked(false);
        final boolean hasAttachments = !mAttachments.isEmpty();
        setInputsEnabled(hasAttachments);
        updateSendButtonState();
        if (!hasAttachments) {
            showStatus(getString(R.string.upload_error_missing_attachments));
            return;
        }
        hideStatus();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_UPLOAD_STARTED, mUploadStarted);
        outState.putBoolean(STATE_CONSENT, mConsentCheck.isChecked());
        outState.putString(STATE_ISSUE, mIssueInput.getText().toString());
        outState.putString(STATE_EMAIL, mEmailInput.getText().toString());
    }

    private void startUpload() {
        if (mAttachments.isEmpty()) {
            showStatus(getString(R.string.upload_error_missing_attachments));
            return;
        }
        if (!mConsentCheck.isChecked()) {
            showStatus(getString(R.string.upload_error_consent_required));
            return;
        }

        final Intent uploadIntent = BugreportUploadService.createIntent(
                this,
                new ArrayList<>(mAttachments),
                getIntent().getStringExtra(Intent.EXTRA_SUBJECT),
                getIntent().getStringExtra(Intent.EXTRA_TEXT),
                mIssueInput.getText().toString().trim(),
                mEmailInput.getText().toString().trim());
        uploadIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        mUploadStarted = true;
        mSendButton.setEnabled(false);
        setUploadingUi(true);
        showStatus(getString(R.string.upload_status_preparing));
        startForegroundService(uploadIntent);
    }

    private void showStatus(String message) {
        if (message != null) {
            mStatusView.setText(message);
            mStatusView.setVisibility(View.VISIBLE);
        }
    }

    private void hideStatus() {
        mStatusView.setVisibility(View.GONE);
    }

    private void setInputsEnabled(boolean enabled) {
        mIssueInput.setEnabled(enabled);
        mEmailInput.setEnabled(enabled);
        mConsentCheck.setEnabled(enabled);
    }

    private void updateSendButtonState() {
        mSendButton.setEnabled(!mUploadStarted && !mAttachments.isEmpty()
                && mConsentCheck.isChecked());
    }

    private void setUploadingUi(boolean uploading) {
        setInputsEnabled(!uploading);
        updateSendButtonState();
        mProgressBar.setVisibility(uploading ? View.VISIBLE : View.GONE);
    }

    private static ArrayList<Uri> extractAttachments(Intent intent) {
        final ArrayList<Uri> attachments = new ArrayList<>();
        if (intent == null) {
            return attachments;
        }

        final String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            final Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            if (stream != null) {
                attachments.add(stream);
            }
            return attachments;
        }

        if (!Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            return attachments;
        }

        final ArrayList<Uri> streams = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM,
                Uri.class);
        if (streams != null) {
            attachments.addAll(streams);
            return attachments;
        }

        final android.content.ClipData clipData = intent.getClipData();
        if (clipData == null) {
            return attachments;
        }
        for (int i = 0; i < clipData.getItemCount(); i++) {
            final Uri uri = clipData.getItemAt(i).getUri();
            if (uri != null) {
                attachments.add(uri);
            }
        }
        return attachments;
    }
}
