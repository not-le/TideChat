package com.tidechat.app;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

/** A right-aligned user bubble, optionally with an image or a file card. */
public class UserMessageView extends LinearLayout {
    private final Context c;
    private final Palette p;
    private final MessageActions actions;
    private final LinearLayout attachment;
    private final TextView attachmentName;
    private final FrameLayout imageBox;
    private final ImageView imageView;
    private final TextView bubble;
    private Message message;
    private File imageFile;

    public UserMessageView(Context context, Palette palette, MessageActions actions) {
        super(context);
        c = context;
        p = palette;
        this.actions = actions;
        setOrientation(VERTICAL);
        setGravity(Gravity.END);
        setPadding(0, Ui.dp(c, 16), 0, Ui.dp(c, 2));

        imageBox = new FrameLayout(c);
        imageBox.setBackground(Ui.bg(p.surfaceAlt, 16, c));
        imageBox.setClipToOutline(true);
        imageBox.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), Ui.dp(c, 16));
            }
        });
        imageView = new ImageView(c);
        imageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        imageView.setAdjustViewBounds(true);
        imageBox.addView(imageView, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        imageBox.setVisibility(GONE);
        LayoutParams ilp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        ilp.bottomMargin = Ui.dp(c, 6);
        addView(imageBox, ilp);
        imageBox.setOnClickListener(v -> openFullImage());
        imageBox.setOnLongClickListener(v -> {
            if (actions != null && message != null) actions.onUserLongPress(message, v);
            return true;
        });

        attachment = new LinearLayout(c);
        attachment.setOrientation(HORIZONTAL);
        attachment.setGravity(Gravity.CENTER_VERTICAL);
        attachment.setBackground(Ui.bg(p.surfaceAlt, 12, c));
        attachment.setPadding(Ui.dp(c, 10), Ui.dp(c, 8), Ui.dp(c, 12), Ui.dp(c, 8));
        IconView file = new IconView(c).glyph(IconView.Glyph.FILE).color(p.text2);
        attachment.addView(file, new LinearLayout.LayoutParams(Ui.dp(c, 16), Ui.dp(c, 16)));
        attachmentName = Ui.text(c, "", 12, p.text2, false);
        attachmentName.setSingleLine(true);
        attachmentName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams anp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        anp.leftMargin = Ui.dp(c, 7);
        attachment.addView(attachmentName, anp);
        attachment.setVisibility(GONE);
        LayoutParams alp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        alp.bottomMargin = Ui.dp(c, 6);
        addView(attachment, alp);

        bubble = Ui.text(c, "", 16, p.text, false);
        bubble.setLineSpacing(Ui.dp(c, 4), 1.2f);
        bubble.setBackground(Ui.bg(p.bubble, new float[]{18, 18, 18, 18, 6, 18, 18, 18}, c));
        bubble.setPadding(Ui.dp(c, 14), Ui.dp(c, 10), Ui.dp(c, 14), Ui.dp(c, 10));
        bubble.setMaxWidth(Math.round(Ui.screenWidth(c) * 0.78f));
        addView(bubble, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
    }

    public Message message() {
        return message;
    }

    public void render(Message m, boolean streaming) {
        message = m;
        boolean hasAttachment = !TextUtils.isEmpty(m.attachmentName);
        attachment.setVisibility(hasAttachment ? VISIBLE : GONE);
        if (hasAttachment) {
            attachmentName.setText(m.attachmentName);
            attachment.setOnLongClickListener(v -> {
                if (actions != null && message != null) actions.onUserLongPress(message, v);
                return true;
            });
        }
        renderImage(m);
        String text = m.content == null ? "" : m.content;
        bubble.setText(text);
        bubble.setVisibility(TextUtils.isEmpty(text) ? GONE : VISIBLE);
        bubble.setOnLongClickListener(v -> {
            if (actions != null && message != null) actions.onUserLongPress(message, v);
            return true;
        });
    }

    private void renderImage(Message m) {
        String path = m.imagePath;
        if (TextUtils.isEmpty(path)) {
            imageBox.setVisibility(GONE);
            imageFile = null;
            imageView.setImageDrawable(null);
            return;
        }
        File file = new File(path);
        if (!file.isFile()) {
            imageBox.setVisibility(GONE);
            imageFile = null;
            return;
        }
        if (imageFile != null && imageFile.getAbsolutePath().equals(file.getAbsolutePath())
                && imageView.getDrawable() != null) {
            imageBox.setVisibility(VISIBLE);
            return;
        }
        imageFile = file;
        Bitmap thumb = ImagePicker.loadThumbnail(file, Ui.dp(c, 620));
        if (thumb == null) {
            imageBox.setVisibility(GONE);
            return;
        }
        int maxWidth = Math.round(Ui.screenWidth(c) * 0.62f);
        int maxHeight = Ui.dp(c, 280);
        float ratio = Math.min(1f, Math.min((float) maxWidth / thumb.getWidth(),
                (float) maxHeight / thumb.getHeight()));
        int w = Math.max(1, Math.round(thumb.getWidth() * ratio));
        int h = Math.max(1, Math.round(thumb.getHeight() * ratio));
        imageView.setImageBitmap(thumb);
        ViewGroup.LayoutParams lp = imageBox.getLayoutParams();
        lp.width = w;
        lp.height = h;
        imageBox.setLayoutParams(lp);
        imageBox.setVisibility(VISIBLE);
    }

    private void openFullImage() {
        if (imageFile == null || !imageFile.isFile()) return;
        Bitmap full = ImagePicker.loadThumbnail(imageFile, 1800);
        if (full == null) return;
        Dialog dialog = new Dialog(c, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        FrameLayout container = new FrameLayout(c);
        container.setBackgroundColor(Color.BLACK);
        ImageView view = new ImageView(c);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImageBitmap(full);
        container.addView(view, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        IconView close = new IconView(c).glyph(IconView.Glyph.CLOSE).color(0xFFFFFFFF);
        close.setBackground(Ui.bg(0x66000000, 999, c));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(Ui.dp(c, 34), Ui.dp(c, 34),
                Gravity.TOP | Gravity.END);
        clp.topMargin = Ui.dp(c, 48);
        clp.rightMargin = Ui.dp(c, 18);
        container.addView(close, clp);
        close.setOnClickListener(v -> dialog.dismiss());
        container.setOnClickListener(v -> dialog.dismiss());
        dialog.setContentView(container);
        dialog.setOnDismissListener(d -> {
            if (!full.isRecycled()) full.recycle();
        });
        dialog.show();
    }
}