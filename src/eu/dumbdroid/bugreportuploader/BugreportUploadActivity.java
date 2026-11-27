package eu.dumbdroid.bugreportuploader;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;

public class BugreportUploadActivity extends Activity {
    private static final String STATE_EMAIL = "email";
    private static final String STATE_ISSUE = "issue";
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
            } else {
                mSendButton.setEnabled(true);
            }
        }
    };

    private ArrayList<Uri> mAttachments;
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
        mEmailInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        mEmailInput.setSingleLine(true);
        mEmailInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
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
        }

        if (mAttachments.isEmpty()) {
            setInputsEnabled(false);
            mSendButton.setEnabled(false);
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
        final boolean hasAttachments = !mAttachments.isEmpty();
        setInputsEnabled(hasAttachments);
        mSendButton.setEnabled(hasAttachments);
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
        outState.putString(STATE_ISSUE, mIssueInput.getText().toString());
        outState.putString(STATE_EMAIL, mEmailInput.getText().toString());
    }

    private void startUpload() {
        if (mAttachments.isEmpty()) {
            showStatus(getString(R.string.upload_error_missing_attachments));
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
    }

    private void setUploadingUi(boolean uploading) {
        setInputsEnabled(!uploading);
        mSendButton.setEnabled(!uploading && !mAttachments.isEmpty());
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
