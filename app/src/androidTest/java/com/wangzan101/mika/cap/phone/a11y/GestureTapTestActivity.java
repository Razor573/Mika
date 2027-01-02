package com.wangzan101.mika.cap.phone.a11y;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.TextView;

/** 浮层手势真机回归的整屏点按探针;只在测试包里,点按次数通过无障碍文字读出。 */
public class GestureTapTestActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView text = new TextView(this);
        text.setText("taps:0");
        text.setTextSize(32f);
        text.setGravity(Gravity.CENTER);
        if (getIntent().getBooleanExtra("bottom", false)) {
            // 模拟底部确认框。无障碍报出的框向下越过屏幕,控件本身没有 ACTION_CLICK。
            text.setText("OK");
            text.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    Rect bounds = new Rect();
                    info.getBoundsInScreen(bounds);
                    bounds.bottom += 800;
                    info.setBoundsInScreen(bounds);
                }
            });
            int[] taps = {0};
            text.setOnTouchListener((v, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_UP) text.setText("taps:" + (++taps[0]));
                return true;
            });
            FrameLayout root = new FrameLayout(this);
            root.addView(text, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 200, Gravity.BOTTOM));
            setContentView(root);
            return;
        }
        text.setClickable(true);
        text.setOnClickListener(v -> {
            int taps = Integer.parseInt(text.getText().toString().substring("taps:".length()));
            text.setText("taps:" + (taps + 1));
        });
        setContentView(text, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }
}
