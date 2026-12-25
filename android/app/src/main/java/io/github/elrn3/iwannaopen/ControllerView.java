package io.github.elrn3.iwannaopen;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.List;

/**
 * On-screen controller drawn over the game.
 *
 * <p>Each button sends a Windows virtual-key code, the same keys the game would get from a keyboard. Any number of
 * fingers can be used, and sliding a finger from one button to another works (useful for left/right). A finger that
 * touches the screen well away from every button is the mouse instead, for games that use it.
 *
 * <p>In edit mode, buttons are dragged around, resized with a second finger (pinch), and tapped to change their key
 * or remove them (the activity shows that dialog).
 *
 * <p>While the game is played with a controller or a keyboard, the buttons are out of sight ({@link #hideAway}).
 */
final class ControllerView extends View {
    /** One button. Its place is kept as fractions of the view's size, so a saved layout fits any screen. */
    static final class TouchButton {
        int vk;
        /** What it says. Not used for the app's own (see {@link ControllerView#label}). */
        String label;
        /** Centre, as fractions of the view's width and height */
        float x, y;
        /** Radius, as a fraction of the view's shorter side */
        float size;

        /** Where it is on screen right now, in pixels */
        float px, py, pr;
        boolean pressed;

        TouchButton(int vk, String label, float x, float y, float size) {
            this.vk = vk;
            this.label = label;
            this.x = x;
            this.y = y;
            this.size = size;
        }
    }

    interface Listener {
        /** A button was tapped in edit mode. */
        void onEditButton(TouchButton button);

        /** One of the app's own buttons ({@link Keys#isApps}) was pressed while playing. */
        void onAppButton(int vk);
    }

    static final float MIN_SIZE = 0.035f, MAX_SIZE = 0.2f;
    /** A finger is on a button within this many radii of its centre (a little more than the drawn circle) */
    private static final float HIT = 1.35f;
    /**
     * A finger that lands beside the game's picture at least this many radii away from every button is the mouse.
     * Closer than that, it's most likely a finger that missed a button and may still slide onto it (between the
     * arrows, for example). On the picture itself, any finger that isn't on a button is the mouse (see mouseSpot).
     */
    private static final float MOUSE_CLEARANCE = 2.2f;
    private static final int NONE = -1;

    private final List<TouchButton> buttons = new ArrayList<>();
    /** No layout was given, so the built-in one is used; it's placed once the view's size is known */
    private boolean builtIn = true;
    private Listener listener;

    // Playing: the finger that is the mouse, and where it was last
    private int mousePointer = NONE;
    private int mouseX, mouseY;

    /** Whether the buttons are out of sight, and whether a finger is on the screen */
    private boolean hidden, touched;

    // Editing
    private boolean editing;
    private TouchButton dragged, selected;
    private int dragPointer = NONE, pinchPointer = NONE;
    private float downX, downY, grabX, grabY, pinchDistance, pinchSize;
    private boolean moved;

    private final float density, touchSlop;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint highlight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintText = new Paint(Paint.ANTI_ALIAS_FLAG);

    ControllerView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        outline.setStyle(Paint.Style.STROKE);
        highlight.setStyle(Paint.Style.STROKE);
        highlight.setColor(Color.rgb(90, 200, 255));
        highlight.setStrokeWidth(3 * density);
        text.setColor(Color.argb(200, 255, 255, 255));
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        hintText.setColor(Color.argb(230, 255, 255, 255));
        hintText.setTextAlign(Paint.Align.CENTER);
        hintText.setShadowLayer(4 * density, 0, 0, Color.BLACK);
        setHapticFeedbackEnabled(true);
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    /** Uses a layout, or the built-in one for null. */
    void setButtons(List<TouchButton> layout) {
        releaseAll();
        buttons.clear();
        dragged = selected = null;
        dragPointer = pinchPointer = NONE;
        builtIn = layout == null;
        if (layout != null) {
            buttons.addAll(layout);
        } else if (getWidth() > 0 && getHeight() > 0) {
            buttons.addAll(builtInLayout(getWidth(), getHeight()));
        }
        placeAll();
    }

    /** The buttons, to save them. */
    List<TouchButton> buttons() {
        return new ArrayList<>(buttons);
    }

    /** Edit mode: back to the built-in layout (until a button is changed again). */
    void resetLayout() {
        setButtons(null);
    }

    /** Whether the buttons are the built-in layout, unchanged. */
    boolean isBuiltIn() {
        return builtIn;
    }

    /** Edit mode: a new button in the middle of the screen. */
    void addButton(int vk) {
        TouchButton b = new TouchButton(vk, Keys.name(vk), 0.5f, 0.5f, 0.07f);
        buttons.add(b);
        builtIn = false;
        selected = b;
        placeAll();
    }

    void removeButton(TouchButton b) {
        buttons.remove(b);
        if (selected == b) selected = null;
        builtIn = false;
        placeAll();
    }

    void setKey(TouchButton b, int vk) {
        b.vk = vk;
        b.label = Keys.name(vk);
        builtIn = false;
        invalidate();
    }

    void setSize(TouchButton b, float size) {
        b.size = clampSize(size);
        builtIn = false;
        place(b);
        updateGestureExclusion();
        invalidate();
    }

    void setEditing(boolean editing) {
        comeBack();
        releaseAll();
        this.editing = editing;
        dragged = selected = null;
        dragPointer = pinchPointer = NONE;
        invalidate();
    }

    /**
     * Takes the buttons out of sight, as the game is played with something else. The next touch brings them back, and
     * works as if they had been there all along.
     */
    void hideAway() {
        if (hidden || touched || editing) return;
        hidden = true;
        animate().alpha(0f).setDuration(200);
        updateGestureExclusion();
    }

    void comeBack() {
        if (!hidden) return;
        hidden = false;
        animate().cancel();
        setAlpha(1f);
        updateGestureExclusion();
    }

    /** Releases every button and the mouse, e.g. when the game is paused. */
    void releaseAll() {
        boolean changed = false;
        for (TouchButton b : buttons) {
            if (b.pressed) {
                b.pressed = false;
                if (!Keys.isApps(b.vk)) NativeBridge.nativeKey(b.vk, false);
                changed = true;
            }
        }
        if (mousePointer != NONE) {
            mousePointer = NONE;
            NativeBridge.nativeMouse(NativeBridge.MOUSE_UP, mouseX, mouseY);
        }
        if (changed) invalidate();
    }

    // Layout

    /** The layout used until one is saved: a d-pad at the bottom left, Jump and Shot at the bottom right. */
    private static List<TouchButton> builtInLayout(int w, int h) {
        // Sizes scale with the shorter side of the screen, so the layout works on phones and tablets alike
        float u = Math.min(w, h) / 8f;
        float left = u * 0.3f, right = w - u * 0.3f, bottom = h - u * 0.3f;
        float dpad = u * 1.15f; // from the d-pad's centre to each arrow
        float dx = left + u * 0.62f + dpad, dy = bottom - u * 0.7f - dpad;
        // The small buttons keep away from the top edge, where a swipe pulls down the status bar
        float top = u * 1.3f;
        List<TouchButton> list = new ArrayList<>();
        list.add(builtInButton(Keys.VK_LEFT, "←", dx - dpad, dy, u * 0.62f, w, h));
        list.add(builtInButton(Keys.VK_RIGHT, "→", dx + dpad, dy, u * 0.62f, w, h));
        list.add(builtInButton(Keys.VK_UP, "↑", dx, dy - dpad, u * 0.55f, w, h));
        list.add(builtInButton(Keys.VK_DOWN, "↓", dx, dy + dpad, u * 0.55f, w, h));
        list.add(builtInButton(Keys.VK_SHIFT, "Jump", right - u * 0.95f, bottom - u * 1.3f, u * 0.95f, w, h));
        list.add(builtInButton(Keys.VK_Z, "Shot", right - u * 3.0f, bottom - u * 0.85f, u * 0.75f, w, h));
        list.add(builtInButton(Keys.VK_R, "R", right - u * 0.5f, top, u * 0.45f, w, h));
        list.add(builtInButton(Keys.VK_RETURN, "Enter", right - u * 1.7f, top, u * 0.45f, w, h));
        list.add(builtInButton(Keys.VK_F2, "F2", left + u * 0.5f, top, u * 0.45f, w, h));
        list.add(builtInButton(Keys.KEY_PANEL, Keys.name(Keys.KEY_PANEL), left + u * 1.7f, top, u * 0.45f, w, h));
        return list;
    }

    private static TouchButton builtInButton(int vk, String label, float px, float py, float pr, int w, int h) {
        return new TouchButton(vk, label, px / w, py / h, pr / Math.min(w, h));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        if (builtIn) {
            releaseAll();
            buttons.clear();
            buttons.addAll(builtInLayout(w, h));
        }
        placeAll();
    }

    private void placeAll() {
        for (TouchButton b : buttons) place(b);
        outline.setStrokeWidth(Math.max(2f, Math.min(getWidth(), getHeight()) / 8f * 0.03f));
        updateGestureExclusion();
        invalidate();
    }

    private void place(TouchButton b) {
        int w = getWidth(), h = getHeight();
        if (Float.isNaN(b.x) && w > 0 && h > 0) findSpot(b, w, h);
        b.px = b.x * w;
        b.py = b.y * h;
        b.pr = b.size * Math.min(w, h);
    }

    /**
     * Places a button that has no place yet: the key list's button, which is added once to layouts saved before it
     * existed (see Layouts). It goes as near as it can to where the built-in layout has it (beside F2) while clear of
     * the other buttons, beside the game's picture if there's room there. The picture isn't known yet, so it's taken to
     * be about 4:3 in the middle, as most games are.
     */
    private void findSpot(TouchButton b, int w, int h) {
        float u = Math.min(w, h) / 8f;
        float r = u * 0.45f, top = u * 1.3f, margin = r * 1.2f;
        float wantX = u * 0.3f + u * 1.7f, wantY = top;
        float side = (w - h * 4f / 3f) / 2f;
        float step = Math.max(4f, u / 8f);
        float[] best = null;
        // First beside the picture, then anywhere
        for (int pass = side >= margin * 2 ? 0 : 1; pass < 2 && best == null; pass++) {
            double bestDistance = Double.MAX_VALUE;
            for (float y = top; y <= h - margin; y += step) {
                for (float x = margin; x <= w - margin; x += step) {
                    if (pass == 0 && x + r > side && x - r < w - side) continue;
                    if (!clearOfButtons(b, x, y, r, w, h)) continue;
                    double distance = Math.hypot(x - wantX, y - wantY);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = new float[] {x, y};
                    }
                }
            }
        }
        if (best == null) best = new float[] {w * 0.5f, top};
        b.x = best[0] / w;
        b.y = best[1] / h;
        b.size = clampSize(r / Math.min(w, h));
    }

    private boolean clearOfButtons(TouchButton self, float x, float y, float r, int w, int h) {
        for (TouchButton other : buttons) {
            if (other == self || Float.isNaN(other.x)) continue;
            float otherR = other.size * Math.min(w, h);
            if (Math.hypot(x - other.x * w, y - other.y * h) < (r + otherR) * HIT) return false;
        }
        return true;
    }

    private void moveTo(TouchButton b, float px, float py) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        b.x = Math.max(0f, Math.min(1f, px / w));
        b.y = Math.max(0f, Math.min(1f, py / h));
        builtIn = false;
        place(b);
        invalidate();
    }

    private static float clampSize(float size) {
        return Math.max(MIN_SIZE, Math.min(MAX_SIZE, size));
    }

    /**
     * With gesture navigation, a swipe in from the left or right edge is "back" (and while the system bars are
     * hidden, the first one brings them back instead). Buttons near those edges are taken out of that, from the
     * button to the edge, so a finger sliding in from the edge over them is just pressing them. Android allows this
     * for up to 200dp of each edge's height.
     */
    private void updateGestureExclusion() {
        if (Build.VERSION.SDK_INT < 29) return;
        int w = getWidth();
        float edge = 48 * density;
        List<Rect> rects = new ArrayList<>();
        for (TouchButton b : buttons) {
            if (hidden) break;
            float r = b.pr * HIT;
            boolean nearLeft = b.px - r < edge, nearRight = b.px + r > w - edge;
            if (nearLeft || nearRight) {
                int left = nearLeft ? 0 : (int) (b.px - r);
                int right = nearRight ? w : (int) Math.ceil(b.px + r);
                rects.add(new Rect(left, (int) (b.py - r), right, (int) Math.ceil(b.py + r)));
            }
        }
        Api29.setSystemGestureExclusionRects(this, rects);
    }

    // Drawing

    @Override
    protected void onDraw(Canvas canvas) {
        if (editing) canvas.drawColor(Color.argb(120, 0, 0, 0));
        for (TouchButton b : buttons) {
            fill.setColor(b.pressed ? Color.argb(130, 255, 255, 255) : Color.argb(45, 255, 255, 255));
            outline.setColor(Color.argb(b.pressed ? 220 : 120, 255, 255, 255));
            canvas.drawCircle(b.px, b.py, b.pr, fill);
            canvas.drawCircle(b.px, b.py, b.pr, outline);
            if (editing && b == selected) {
                canvas.drawCircle(b.px, b.py, b.pr + highlight.getStrokeWidth() * 1.5f, highlight);
            }
            String label = label(b);
            float size = label.length() <= 2 ? b.pr * 0.8f : b.pr * 0.5f;
            text.setTextSize(size);
            float room = b.pr * 1.7f, width = text.measureText(label);
            if (width > room) {
                size *= room / width;
                text.setTextSize(size);
            }
            canvas.drawText(label, b.px, b.py + size * 0.35f, text);
        }
        if (editing) {
            float size = Math.max(14 * density, Math.min(getWidth(), getHeight()) / 26f);
            hintText.setTextSize(size);
            float x = getWidth() / 2f, y = getHeight() * 0.45f;
            canvas.drawText(getContext().getString(R.string.edit_hint_move), x, y, hintText);
            canvas.drawText(getContext().getString(R.string.edit_hint_tap), x, y + size * 1.6f, hintText);
        }
    }

    /** What a button says. The app's own are named in the language it's in now, whatever a saved layout calls them. */
    private String label(TouchButton b) {
        switch (b.vk) {
            case Keys.KEY_PANEL: return getContext().getString(R.string.keys_button);
            case Keys.REPORT: return getContext().getString(R.string.report_button);
            default: return b.label;
        }
    }

    // Touch

    /** The button under a finger: the nearest one, if the finger is within a slightly enlarged circle around it. */
    private TouchButton hit(float x, float y) {
        TouchButton best = null;
        float bestDistance = Float.MAX_VALUE;
        for (TouchButton b : buttons) {
            float dx = x - b.px, dy = y - b.py;
            float distance = (float) Math.sqrt(dx * dx + dy * dy) / Math.max(1f, b.pr);
            if (distance < HIT && distance < bestDistance) {
                best = b;
                bestDistance = distance;
            }
        }
        return best;
    }

    /**
     * Whether a finger that lands here is the mouse. On the game's picture it is unless it's on a button, so the game
     * can be clicked right up to the buttons (I Wanna Go The Parallel World has blocks to drag from beside the
     * arrows); beside the picture, only well away from the buttons.
     */
    private boolean mouseSpot(float x, float y) {
        if (NativeBridge.nativeOnGame(Math.round(x), Math.round(y))) return hit(x, y) == null;
        return awayFromButtons(x, y);
    }

    private boolean awayFromButtons(float x, float y) {
        for (TouchButton b : buttons) {
            float dx = x - b.px, dy = y - b.py, r = b.pr * MOUSE_CLEARANCE;
            if (dx * dx + dy * dy < r * r) return false;
        }
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        touched = action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL;
        comeBack();
        if (editing) editTouch(e);
        else playTouch(e);
        return true;
    }

    private void playTouch(MotionEvent e) {
        int action = e.getActionMasked();
        int index = e.getActionIndex();
        boolean down = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN;
        boolean up = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP;

        // The mouse: one finger that went down where it counts as the mouse
        if (down && mousePointer == NONE && mouseSpot(e.getX(index), e.getY(index))) {
            mousePointer = e.getPointerId(index);
            mouse(NativeBridge.MOUSE_DOWN, e.getX(index), e.getY(index));
        } else if (mousePointer != NONE) {
            int i = e.findPointerIndex(mousePointer);
            if (action == MotionEvent.ACTION_CANCEL || i < 0) {
                mousePointer = NONE;
                NativeBridge.nativeMouse(NativeBridge.MOUSE_UP, mouseX, mouseY);
            } else if (up && i == index) {
                mousePointer = NONE;
                mouse(NativeBridge.MOUSE_UP, e.getX(i), e.getY(i));
            } else if (action == MotionEvent.ACTION_MOVE) {
                mouse(NativeBridge.MOUSE_MOVE, e.getX(i), e.getY(i));
            }
        }

        // The buttons: each other finger holds the button it's on
        int lifted = up ? index : NONE;
        List<TouchButton> held = new ArrayList<>();
        if (action != MotionEvent.ACTION_CANCEL) {
            for (int i = 0; i < e.getPointerCount(); i++) {
                if (i == lifted || e.getPointerId(i) == mousePointer) continue;
                TouchButton b = hit(e.getX(i), e.getY(i));
                if (b != null) held.add(b);
            }
        }
        int apps = 0;
        boolean changed = false, newPress = false;
        for (TouchButton b : buttons) {
            boolean now = held.contains(b);
            if (now != b.pressed) {
                b.pressed = now;
                if (!Keys.isApps(b.vk)) NativeBridge.nativeKey(b.vk, now);
                else if (now) apps = b.vk;
                changed = true;
                newPress |= now;
            }
        }
        if (changed) invalidate();
        if (newPress) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (apps != 0 && listener != null) listener.onAppButton(apps);
    }

    private void mouse(int action, float x, float y) {
        int ix = Math.round(x), iy = Math.round(y);
        if (action == NativeBridge.MOUSE_MOVE && ix == mouseX && iy == mouseY) return;
        mouseX = ix;
        mouseY = iy;
        NativeBridge.nativeMouse(action, ix, iy);
    }

    private void editTouch(MotionEvent e) {
        int index = e.getActionIndex();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragged = selected = hit(e.getX(), e.getY());
                if (dragged != null) {
                    dragPointer = e.getPointerId(0);
                    downX = e.getX();
                    downY = e.getY();
                    grabX = dragged.px - downX;
                    grabY = dragged.py - downY;
                    moved = false;
                }
                invalidate();
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                // A second finger resizes the button being held
                if (dragged != null && pinchPointer == NONE) {
                    pinchPointer = e.getPointerId(index);
                    pinchDistance = pinchDistance(e);
                    pinchSize = dragged.size;
                    moved = true;
                }
                break;
            case MotionEvent.ACTION_MOVE: {
                if (dragged == null) break;
                int i = e.findPointerIndex(dragPointer);
                if (i < 0) break;
                float x = e.getX(i), y = e.getY(i);
                if (!moved && Math.hypot(x - downX, y - downY) > touchSlop) moved = true;
                if (pinchPointer != NONE && pinchDistance > 0) {
                    float distance = pinchDistance(e);
                    if (distance > 0) dragged.size = clampSize(pinchSize * distance / pinchDistance);
                }
                if (moved) moveTo(dragged, x + grabX, y + grabY);
                break;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int id = e.getPointerId(index);
                if (id == pinchPointer) {
                    pinchPointer = NONE;
                } else if (id == dragPointer) {
                    // The finger holding the button let go first: that ends the drag
                    dragged = null;
                    dragPointer = pinchPointer = NONE;
                    updateGestureExclusion();
                }
                break;
            }
            case MotionEvent.ACTION_UP: {
                TouchButton tapped = moved ? null : dragged;
                dragged = null;
                dragPointer = pinchPointer = NONE;
                updateGestureExclusion();
                if (tapped != null && listener != null) listener.onEditButton(tapped);
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                dragged = null;
                dragPointer = pinchPointer = NONE;
                updateGestureExclusion();
                break;
            default:
                break;
        }
    }

    private float pinchDistance(MotionEvent e) {
        int a = e.findPointerIndex(dragPointer), b = e.findPointerIndex(pinchPointer);
        if (a < 0 || b < 0) return 0;
        return (float) Math.hypot(e.getX(a) - e.getX(b), e.getY(a) - e.getY(b));
    }

    /** Kept in a separate class so older Android versions never load the newer API. */
    private static final class Api29 {
        static void setSystemGestureExclusionRects(View view, List<Rect> rects) {
            view.setSystemGestureExclusionRects(rects);
        }
    }
}
