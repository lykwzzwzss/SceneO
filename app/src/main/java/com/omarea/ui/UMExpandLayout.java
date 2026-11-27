package com.omarea.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.RelativeLayout;

public class UMExpandLayout extends RelativeLayout {

    public UMExpandLayout(Context context) {
        this(context, null);
    }

    public UMExpandLayout(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public UMExpandLayout(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        initView();
    }

    private boolean isExpand;
    private long animationDuration;
    private ValueAnimator heightAnimator;

    private void initView() {
        isExpand = true;
        animationDuration = 150;
    }

    /**
     * @param isExpand 初始状态是否折叠
     */
    public void initExpand(boolean isExpand) {
        cancelAnimation();
        this.isExpand = isExpand;
        setViewHeight(this, isExpand ? ViewGroup.LayoutParams.WRAP_CONTENT : 0);
    }

    /**
     * 设置动画时间
     *
     * @param animationDuration 动画时间
     */
    public void setAnimationDuration(long animationDuration) {
        this.animationDuration = animationDuration;
    }

    public static void setViewHeight(View view, int height) {
        final ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params == null || params.height == height) return;
        params.height = height;
        view.requestLayout();
    }

    private void cancelAnimation() {
        ValueAnimator running = heightAnimator;
        heightAnimator = null;
        if (running != null) running.cancel();
    }

    private void animateToggle() {
        final ViewGroup.LayoutParams params = getLayoutParams();
        if (params == null) return;
        final int from = params.height >= 0 ? params.height : getHeight();
        cancelAnimation();
        if (!ValueAnimator.areAnimatorsEnabled() || getWidth() == 0) {
            setViewHeight(this, isExpand ? ViewGroup.LayoutParams.WRAP_CONTENT : 0);
            return;
        }

        int to = 0;
        if (isExpand) {
            measure(MeasureSpec.makeMeasureSpec(getWidth(), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            to = getMeasuredHeight();
        }
        ValueAnimator animation = ValueAnimator.ofInt(from, to);
        heightAnimator = animation;
        animation.setDuration(animationDuration);
        animation.setInterpolator(new DecelerateInterpolator());
        animation.addUpdateListener(frame -> setViewHeight(this, (int) frame.getAnimatedValue()));
        animation.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator completed) {
                if (heightAnimator != completed) return;
                heightAnimator = null;
                setViewHeight(UMExpandLayout.this, isExpand ? ViewGroup.LayoutParams.WRAP_CONTENT : 0);
            }
        });
        animation.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAnimation();
        setViewHeight(this, isExpand ? ViewGroup.LayoutParams.WRAP_CONTENT : 0);
        super.onDetachedFromWindow();
    }

    public boolean isExpand() {
        return isExpand;
    }

    /**
     * 折叠view
     */
    public void collapse() {
        isExpand = false;
        animateToggle();
    }

    /**
     * 展开view
     */
    public void expand() {
        isExpand = true;
        animateToggle();
    }

    public void toggleExpand() {
        if (isExpand) {
            collapse();
        } else {
            expand();
        }
    }

}
