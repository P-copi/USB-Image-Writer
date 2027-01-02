package com.pcopi.bydphonespace;

import android.content.Context;
import android.graphics.Matrix;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.GestureDetector;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

public class ZoomImageView extends ImageView {
    public interface SwipeListener {
        void onSwipeLeft();
        void onSwipeRight();
    }

    private final Matrix matrix = new Matrix();
    private final ScaleGestureDetector scaleDetector;
    private float scale = 1f;
    private float lastX, lastY;
    private float downX, downY;
    private long downTime;
    private boolean dragging,multiTouch;
    private SwipeListener swipeListener;
    private GestureDetector detailGestures;
    private float maxZoom=5f,fitScale=1f;

    public ZoomImageView(Context context) { this(context, null); }

    public ZoomImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setScaleType(ScaleType.MATRIX);
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                float factor = detector.getScaleFactor();
                float next = scale * factor;
                if (next < 1f) factor = 1f / scale;
                if (next > maxZoom) factor = maxZoom / scale;
                scale *= factor;
                matrix.postScale(factor, factor, detector.getFocusX(), detector.getFocusY());
                constrain();
                return true;
            }
        });
    }

    public void setSwipeListener(SwipeListener listener) {
        this.swipeListener = listener;
    }

    /** Opt-in only for Direct Transfer; other existing viewers keep their original behavior. */
    public void enableDetailGestures(Runnable singleTap){
        maxZoom=32f;
        scaleDetector.setQuickScaleEnabled(false);
        detailGestures=new GestureDetector(getContext(),new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onSingleTapConfirmed(MotionEvent e){if(singleTap!=null)singleTap.run();return true;}
            @Override public boolean onDoubleTap(MotionEvent e){
                if(getDrawable()==null)return true;
                if(isZoomed())resetZoom();
                else zoomAround(Math.max(2f,1f/fitScale),e.getX(),e.getY());
                return true;
            }
        });
    }
    private void zoomAround(float absolute,float x,float y){
        float next=Math.max(1f,Math.min(maxZoom,absolute));
        matrix.postScale(next/scale,next/scale,x,y);scale=next;constrain();
    }
    public void zoomToPixels(){
        if(getDrawable()!=null){resetZoom();zoomAround(Math.max(1f,1f/fitScale),getWidth()/2f,getHeight()/2f);}
    }

    public boolean isZoomed() {
        return scale > 1.04f;
    }

    public void zoomBy(float factor) {
        if(getDrawable()==null||factor<=0)return;
        float next=Math.max(1f,Math.min(maxZoom,scale*factor));
        if(next<=1.001f){resetZoom();return;}
        matrix.postScale(next/scale,next/scale,getWidth()/2f,getHeight()/2f);
        scale=next;constrain();
    }

    private void constrain() {
        if(getDrawable()==null||getWidth()==0||getHeight()==0)return;
        android.graphics.RectF r=new android.graphics.RectF(0,0,getDrawable().getIntrinsicWidth(),getDrawable().getIntrinsicHeight());
        matrix.mapRect(r);
        float dx=r.width()<=getWidth()?(getWidth()-r.width())/2f-r.left:r.left>0?-r.left:r.right<getWidth()?getWidth()-r.right:0;
        float dy=r.height()<=getHeight()?(getHeight()-r.height())/2f-r.top:r.top>0?-r.top:r.bottom<getHeight()?getHeight()-r.bottom:0;
        matrix.postTranslate(dx,dy);setImageMatrix(matrix);
    }

    public void resetZoom() {
        scale = 1f;
        matrix.reset();
        fitToView();
    }

    private void fitToView() {
        if (getDrawable() == null || getWidth() == 0 || getHeight() == 0) return;
        float dw = getDrawable().getIntrinsicWidth();
        float dh = getDrawable().getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return;
        float s = Math.min((float)getWidth()/dw, (float)getHeight()/dh);
        fitScale=s;
        float dx = (getWidth() - dw*s) / 2f;
        float dy = (getHeight() - dh*s) / 2f;
        matrix.reset();
        matrix.postScale(s, s);
        matrix.postTranslate(dx, dy);
        setImageMatrix(matrix);
        scale = 1f;
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w,h,oldw,oldh);
        post(this::fitToView);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        if(detailGestures!=null)detailGestures.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = event.getX();
                downY = lastY = event.getY();
                downTime = System.currentTimeMillis();
                dragging = true;multiTouch=false;
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                multiTouch=true;return true;
            case MotionEvent.ACTION_POINTER_UP:
                int remaining=event.getActionIndex()==0?1:0;
                if(remaining<event.getPointerCount()){lastX=event.getX(remaining);lastY=event.getY(remaining);}
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging && !scaleDetector.isInProgress() && scale > 1.04f) {
                    float dx = event.getX() - lastX;
                    float dy = event.getY() - lastY;
                    matrix.postTranslate(dx, dy);
                    constrain();
                }
                lastX = event.getX();
                lastY = event.getY();
                return true;

            case MotionEvent.ACTION_UP:
                if (!multiTouch && !scaleDetector.isInProgress() && scale <= 1.04f && swipeListener != null) {
                    float dx = event.getX() - downX;
                    float dy = event.getY() - downY;
                    long elapsed = Math.max(1, System.currentTimeMillis() - downTime);
                    float velocity = Math.abs(dx) * 1000f / elapsed;
                    float minDistance = getResources().getDisplayMetrics().density * 72f;
                    boolean horizontal = Math.abs(dx) > Math.abs(dy) * 1.35f;
                    boolean fastEnough = Math.abs(dx) >= minDistance || velocity > 650f;
                    if (horizontal && fastEnough) {
                        if (dx < 0) swipeListener.onSwipeLeft();
                        else swipeListener.onSwipeRight();
                    }
                }
                dragging = false;
                return true;

            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                return true;
        }
        return true;
    }
}
