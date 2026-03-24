package com.rodrigo.mario.game;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

public class GameView extends SurfaceView implements Runnable {
    private static final String TAG = "GameView";

    private static final float TILE_SIZE = 96f;
    private static final float PLAYER_WIDTH = TILE_SIZE * 0.75f;
    private static final float PLAYER_HEIGHT = TILE_SIZE * 0.95f;
    private static final float PLAYER_SPEED = TILE_SIZE * 6.3f;
    private static final float GRAVITY = TILE_SIZE * 24f;
    private static final float JUMP_FORCE = TILE_SIZE * 10.2f;
    private static final int STARTING_LIVES = 3;

    private final SurfaceHolder holder;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Thread gameThread;
    private volatile boolean running;

    private int screenW;
    private int screenH;

    private float cameraX;
    private float controlCircleRadius;

    private float menuPulse;

    private boolean leftPressed;
    private boolean rightPressed;
    private boolean jumpPressed;
    private boolean jumpConsumed;

    private float leftTapTimer;
    private float rightTapTimer;
    private static final float TAP_MOVE_DURATION = 0.14f;

    private GameState gameState = GameState.MENU;
    private int levelIndex;
    private int totalCoins;
    private int lives = STARTING_LIVES;
    private float stateTimer;

    private final RectF tempRect = new RectF();

    private Level currentLevel;
    private Player player;
    private final List<Coin> coins = new ArrayList<>();
    private final List<Enemy> enemies = new ArrayList<>();

    private enum GameState {
        MENU,
        PLAYING,
        LEVEL_COMPLETE,
        GAME_OVER,
        VICTORY
    }

    public GameView(Context context) {
        super(context);
        holder = getHolder();
        setFocusable(true);
        setFocusableInTouchMode(true);
        requestFocus();
    }

    public void resume() {
        if (running) {
            return;
        }
        running = true;
        gameThread = new Thread(this, "MarioGameThread");
        gameThread.start();
    }

    public void pause() {
        running = false;
        if (gameThread != null) {
            try {
                gameThread.join();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public void hideSystemUI() {
        setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        );
    }

    @Override
    public void run() {
        long lastTime = System.nanoTime();

        while (running) {
            if (!holder.getSurface().isValid()) {
                try {
                    Thread.sleep(16);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                continue;
            }

            long now = System.nanoTime();
            float dt = Math.min((now - lastTime) / 1_000_000_000f, 1f / 20f);
            lastTime = now;

            ensureInitialized(getWidth(), getHeight());

            update(dt);
            render();
        }
    }

    private void ensureInitialized(int width, int height) {
        if (width <= 0 || height <= 0) {
            return;
        }

        if (screenW != width || screenH != height) {
            screenW = width;
            screenH = height;
            controlCircleRadius = Math.min(screenW, screenH) * 0.09f;
        }

        if (currentLevel == null || player == null) {
            loadLevel(0, true);
        }
    }

    private void update(float dt) {
        stateTimer += dt;

        if (gameState == GameState.MENU) {
            menuPulse += dt * 2.2f;
            return;
        }

        if (gameState == GameState.GAME_OVER || gameState == GameState.VICTORY) {
            return;
        }

        if (gameState == GameState.LEVEL_COMPLETE) {
            if (stateTimer > 1.2f) {
                int nextIndex = levelIndex + 1;
                if (nextIndex >= LevelData.LEVELS.size()) {
                    gameState = GameState.VICTORY;
                    stateTimer = 0f;
                } else {
                    loadLevel(nextIndex, false);
                    gameState = GameState.PLAYING;
                    stateTimer = 0f;
                }
            }
            return;
        }

        updatePlayer(dt);
        updateCoins();
        updateEnemies(dt);
        updateCamera(dt);

        if (player.y > currentLevel.height * TILE_SIZE + TILE_SIZE * 2f) {
            playerHit();
        }

        if (player.intersects(currentLevel.flagRect)) {
            gameState = GameState.LEVEL_COMPLETE;
            stateTimer = 0f;
            leftPressed = false;
            rightPressed = false;
            jumpPressed = false;
        }
    }

    private void updatePlayer(float dt) {
        if (leftTapTimer > 0f) {
            leftTapTimer -= dt;
            if (leftTapTimer <= 0f) {
                leftTapTimer = 0f;
            }
        }
        if (rightTapTimer > 0f) {
            rightTapTimer -= dt;
            if (rightTapTimer <= 0f) {
                rightTapTimer = 0f;
            }
        }

        float desiredVx = 0f;
        if (leftPressed || leftTapTimer > 0f) {
            desiredVx -= PLAYER_SPEED;
        }
        if (rightPressed || rightTapTimer > 0f) {
            desiredVx += PLAYER_SPEED;
        }
        player.vx = desiredVx;

        if (jumpPressed && player.onGround && !jumpConsumed) {
            player.vy = -JUMP_FORCE;
            player.onGround = false;
            jumpConsumed = true;
        }
        if (!jumpPressed) {
            jumpConsumed = false;
        }

        player.vy += GRAVITY * dt;
        if (player.vy > TILE_SIZE * 16f) {
            player.vy = TILE_SIZE * 16f;
        }

        player.x += player.vx * dt;
        resolveHorizontalCollisions();

        player.y += player.vy * dt;
        resolveVerticalCollisions();

        float levelWidthPx = currentLevel.width * TILE_SIZE;
        float maxX = levelWidthPx - player.width;
        player.x = clamp(player.x, 0f, maxX);
    }

    private void resolveHorizontalCollisions() {
        RectF bounds = player.rect();
        int startCol = (int) Math.floor(bounds.left / TILE_SIZE);
        int endCol = (int) Math.floor((bounds.right - 1f) / TILE_SIZE);
        int startRow = (int) Math.floor(bounds.top / TILE_SIZE);
        int endRow = (int) Math.floor((bounds.bottom - 1f) / TILE_SIZE);

        for (int row = startRow; row <= endRow; row++) {
            for (int col = startCol; col <= endCol; col++) {
                if (!currentLevel.isSolid(col, row)) {
                    continue;
                }
                tempRect.set(col * TILE_SIZE, row * TILE_SIZE,
                        (col + 1) * TILE_SIZE, (row + 1) * TILE_SIZE);
                if (RectF.intersects(bounds, tempRect)) {
                    if (player.vx > 0) {
                        player.x = tempRect.left - player.width;
                    } else if (player.vx < 0) {
                        player.x = tempRect.right;
                    }
                    player.vx = 0;
                    bounds = player.rect();
                }
            }
        }
    }

    private void resolveVerticalCollisions() {
        player.onGround = false;

        RectF bounds = player.rect();
        int startCol = (int) Math.floor(bounds.left / TILE_SIZE);
        int endCol = (int) Math.floor((bounds.right - 1f) / TILE_SIZE);
        int startRow = (int) Math.floor(bounds.top / TILE_SIZE);
        int endRow = (int) Math.floor((bounds.bottom - 1f) / TILE_SIZE);

        for (int row = startRow; row <= endRow; row++) {
            for (int col = startCol; col <= endCol; col++) {
                if (!currentLevel.isSolid(col, row)) {
                    continue;
                }
                tempRect.set(col * TILE_SIZE, row * TILE_SIZE,
                        (col + 1) * TILE_SIZE, (row + 1) * TILE_SIZE);
                if (RectF.intersects(bounds, tempRect)) {
                    if (player.vy > 0) {
                        player.y = tempRect.top - player.height;
                        player.vy = 0;
                        player.onGround = true;
                    } else if (player.vy < 0) {
                        player.y = tempRect.bottom;
                        player.vy = 0;
                    }
                    bounds = player.rect();
                }
            }
        }
    }

    private void updateCoins() {
        Iterator<Coin> it = coins.iterator();
        while (it.hasNext()) {
            Coin coin = it.next();
            if (player.intersects(coin.rect())) {
                totalCoins++;
                it.remove();
            }
        }
    }

    private void updateEnemies(float dt) {
        Iterator<Enemy> it = enemies.iterator();
        while (it.hasNext()) {
            Enemy enemy = it.next();
            enemy.update(dt, currentLevel);

            if (player.intersects(enemy.rect())) {
                boolean stomped = player.vy > TILE_SIZE * 1.5f
                        && player.y + player.height * 0.6f < enemy.y + enemy.height * 0.5f;
                if (stomped) {
                    player.vy = -JUMP_FORCE * 0.55f;
                    it.remove();
                } else {
                    playerHit();
                    return;
                }
            }
        }
    }

    private void updateCamera(float dt) {
        float target = player.x + player.width / 2f - screenW / 2f;
        float maxCamera = Math.max(0f, currentLevel.width * TILE_SIZE - screenW);
        target = clamp(target, 0f, maxCamera);
        float smoothing = 1f - (float) Math.exp(-dt * 7f);
        cameraX += (target - cameraX) * smoothing;
    }

    private void playerHit() {
        lives--;
        leftPressed = false;
        rightPressed = false;
        jumpPressed = false;
        jumpConsumed = false;

        if (lives <= 0) {
            gameState = GameState.GAME_OVER;
            stateTimer = 0f;
            return;
        }

        spawnPlayer();
        stateTimer = 0f;
    }

    private void loadLevel(int index, boolean fromMenu) {
        levelIndex = index;
        LevelData.LevelSpec spec = LevelData.LEVELS.get(index);
        currentLevel = Level.from(spec.rows);
        coins.clear();
        enemies.clear();

        for (int row = 0; row < currentLevel.height; row++) {
            for (int col = 0; col < currentLevel.width; col++) {
                char tile = currentLevel.get(col, row);
                if (tile == 'C') {
                    coins.add(new Coin(col * TILE_SIZE + TILE_SIZE * 0.2f,
                            row * TILE_SIZE + TILE_SIZE * 0.2f,
                            TILE_SIZE * 0.6f,
                            TILE_SIZE * 0.6f));
                } else if (tile == 'E') {
                    enemies.add(new Enemy(col * TILE_SIZE + TILE_SIZE * 0.16f,
                            row * TILE_SIZE + TILE_SIZE * 0.2f,
                            TILE_SIZE * 0.7f,
                            TILE_SIZE * 0.75f));
                }
            }
        }

        spawnPlayer();
        cameraX = 0f;

        if (fromMenu) {
            gameState = GameState.MENU;
        } else {
            gameState = GameState.PLAYING;
        }
        stateTimer = 0f;
    }

    private void spawnPlayer() {
        float spawnX = currentLevel.spawnCol * TILE_SIZE + TILE_SIZE * 0.1f;
        float spawnY = currentLevel.spawnRow * TILE_SIZE - TILE_SIZE * 0.1f;
        player = new Player(spawnX, spawnY, PLAYER_WIDTH, PLAYER_HEIGHT);
    }

    private void restartGame() {
        lives = STARTING_LIVES;
        totalCoins = 0;
        leftPressed = false;
        rightPressed = false;
        jumpPressed = false;
        jumpConsumed = false;
        loadLevel(0, false);
    }

    private void render() {
        Canvas canvas = null;
        try {
            canvas = holder.lockCanvas();
            if (canvas == null) {
                return;
            }

            ensureInitialized(canvas.getWidth(), canvas.getHeight());

            drawBackground(canvas);

            if (currentLevel != null && player != null) {
                canvas.save();
                canvas.translate(-cameraX, 0f);
                drawWorld(canvas);
                canvas.restore();
            } else {
                drawLoading(canvas);
            }

            drawControls(canvas);
            if (currentLevel != null && player != null) {
                drawHud(canvas);
            }
            drawStateOverlay(canvas);
        } catch (Exception e) {
            Log.e(TAG, "Render frame failed", e);
            if (canvas != null) {
                try {
                    canvas.drawColor(Color.BLACK);
                    drawError(canvas);
                } catch (Exception ignored) {
                    // Do not crash while attempting to display fallback.
                }
            }
        } finally {
            if (canvas != null) {
                holder.unlockCanvasAndPost(canvas);
            }
        }
    }

    private void drawLoading(Canvas canvas) {
        paint.setColor(Color.WHITE);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(Math.min(canvas.getWidth(), canvas.getHeight()) * 0.06f);
        canvas.drawText("Loading...", canvas.getWidth() * 0.5f, canvas.getHeight() * 0.5f, paint);
        paint.setTextAlign(Paint.Align.LEFT);
    }

    private void drawError(Canvas canvas) {
        paint.setColor(Color.WHITE);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(Math.min(canvas.getWidth(), canvas.getHeight()) * 0.055f);
        canvas.drawText("Rendering error", canvas.getWidth() * 0.5f, canvas.getHeight() * 0.48f, paint);
        paint.setTextSize(Math.min(canvas.getWidth(), canvas.getHeight()) * 0.04f);
        canvas.drawText("Check Logcat tag: GameView", canvas.getWidth() * 0.5f, canvas.getHeight() * 0.56f, paint);
        paint.setTextAlign(Paint.Align.LEFT);
    }

    private void drawBackground(Canvas canvas) {
        int topColor = Color.rgb(68, 188, 255);
        int bottomColor = Color.rgb(196, 240, 255);
        paint.setShader(new LinearGradient(0f, 0f, 0f, screenH, topColor, bottomColor, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, screenW, screenH, paint);

        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.argb(90, 255, 255, 255));
        float cloudBaseY = screenH * 0.18f;
        canvas.drawOval(new RectF(screenW * 0.12f, cloudBaseY, screenW * 0.34f, cloudBaseY + 85f), paint);
        canvas.drawOval(new RectF(screenW * 0.45f, cloudBaseY + 40f, screenW * 0.72f, cloudBaseY + 130f), paint);

        paint.setColor(Color.rgb(115, 198, 114));
        float hillY = screenH * 0.77f;
        canvas.drawOval(new RectF(-100f, hillY - 160f, screenW * 0.55f, hillY + 180f), paint);
        paint.setColor(Color.rgb(95, 173, 98));
        canvas.drawOval(new RectF(screenW * 0.35f, hillY - 190f, screenW + 220f, hillY + 200f), paint);
    }

    private void drawWorld(Canvas canvas) {
        float levelHeightPx = currentLevel.height * TILE_SIZE;

        paint.setColor(Color.rgb(124, 198, 82));
        canvas.drawRect(0f, levelHeightPx - TILE_SIZE * 1.2f,
                currentLevel.width * TILE_SIZE, levelHeightPx + TILE_SIZE * 4f, paint);

        int firstCol = Math.max(0, (int) (cameraX / TILE_SIZE) - 1);
        int lastCol = Math.min(currentLevel.width - 1, (int) ((cameraX + screenW) / TILE_SIZE) + 1);

        for (int row = 0; row < currentLevel.height; row++) {
            for (int col = firstCol; col <= lastCol; col++) {
                char tile = currentLevel.get(col, row);
                if (tile == '#') {
                    float x = col * TILE_SIZE;
                    float y = row * TILE_SIZE;
                    paint.setColor(Color.rgb(159, 99, 47));
                    canvas.drawRect(x, y, x + TILE_SIZE, y + TILE_SIZE, paint);
                    paint.setColor(Color.rgb(102, 59, 28));
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(4f);
                    canvas.drawRect(x + 2f, y + 2f, x + TILE_SIZE - 2f, y + TILE_SIZE - 2f, paint);
                    paint.setStyle(Paint.Style.FILL);
                }
            }
        }

        paint.setColor(Color.rgb(230, 244, 255));
        canvas.drawRect(currentLevel.flagRect, paint);
        paint.setColor(Color.rgb(232, 58, 68));
        canvas.drawRect(currentLevel.flagRect.left,
                currentLevel.flagRect.top,
                currentLevel.flagRect.left + TILE_SIZE * 0.7f,
                currentLevel.flagRect.top + TILE_SIZE * 0.65f,
                paint);

        for (Coin coin : coins) {
            RectF r = coin.rect();
            paint.setColor(Color.rgb(255, 210, 47));
            canvas.drawOval(r, paint);
            paint.setColor(Color.rgb(255, 240, 153));
            canvas.drawOval(new RectF(r.left + r.width() * 0.2f, r.top + r.height() * 0.2f,
                    r.right - r.width() * 0.2f, r.bottom - r.height() * 0.2f), paint);
        }

        for (Enemy enemy : enemies) {
            RectF r = enemy.rect();
            paint.setColor(Color.rgb(129, 67, 48));
            canvas.drawRoundRect(r, 14f, 14f, paint);
            paint.setColor(Color.WHITE);
            float eyeSize = r.width() * 0.14f;
            canvas.drawCircle(r.left + r.width() * 0.35f, r.top + r.height() * 0.36f, eyeSize, paint);
            canvas.drawCircle(r.left + r.width() * 0.65f, r.top + r.height() * 0.36f, eyeSize, paint);
            paint.setColor(Color.BLACK);
            canvas.drawCircle(r.left + r.width() * 0.37f, r.top + r.height() * 0.38f, eyeSize * 0.45f, paint);
            canvas.drawCircle(r.left + r.width() * 0.67f, r.top + r.height() * 0.38f, eyeSize * 0.45f, paint);
        }

        RectF p = player.rect();
        paint.setColor(Color.rgb(213, 57, 62));
        canvas.drawRoundRect(p.left, p.top, p.right, p.bottom, 18f, 18f, paint);
        paint.setColor(Color.rgb(34, 90, 210));
        canvas.drawRect(p.left + p.width() * 0.2f, p.top + p.height() * 0.45f,
                p.right - p.width() * 0.2f, p.bottom - p.height() * 0.05f, paint);
        paint.setColor(Color.rgb(255, 225, 184));
        canvas.drawRect(p.left + p.width() * 0.22f, p.top + p.height() * 0.18f,
                p.right - p.width() * 0.22f, p.top + p.height() * 0.5f, paint);
    }

    private void drawHud(Canvas canvas) {
        paint.setColor(Color.argb(138, 0, 0, 0));
        canvas.drawRoundRect(28f, 24f, screenW - 28f, 116f, 28f, 28f, paint);

        paint.setColor(Color.WHITE);
        paint.setTextSize(46f);
        paint.setFakeBoldText(true);
        String hud = String.format(Locale.US, "Nivel %d/%d   Moedas %d   Vidas %d",
                levelIndex + 1, LevelData.LEVELS.size(), totalCoins, lives);
        canvas.drawText(hud, 48f, 86f, paint);
        paint.setFakeBoldText(false);
    }

    private void drawControls(Canvas canvas) {
        if (gameState != GameState.PLAYING) {
            return;
        }

        float centerY = screenH - controlCircleRadius - 44f;
        float leftCx = controlCircleRadius + 44f;
        float rightCx = leftCx + controlCircleRadius * 2.35f;
        float jumpCx = screenW - controlCircleRadius - 44f;

        drawButton(canvas, leftCx, centerY, controlCircleRadius, leftPressed, "<");
        drawButton(canvas, rightCx, centerY, controlCircleRadius, rightPressed, ">");
        drawButton(canvas, jumpCx, centerY, controlCircleRadius * 1.1f, jumpPressed, "JUMP");
    }

    private void drawButton(Canvas canvas, float cx, float cy, float radius, boolean active, String text) {
        paint.setColor(active ? Color.argb(215, 255, 255, 255) : Color.argb(125, 255, 255, 255));
        canvas.drawCircle(cx, cy, radius, paint);

        paint.setColor(Color.argb(160, 0, 0, 0));
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(5f);
        canvas.drawCircle(cx, cy, radius - 3f, paint);
        paint.setStyle(Paint.Style.FILL);

        paint.setColor(Color.rgb(40, 40, 40));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(text.length() > 1 ? radius * 0.52f : radius * 0.85f);
        canvas.drawText(text, cx, cy + radius * 0.24f, paint);
        paint.setTextAlign(Paint.Align.LEFT);
    }

    private void drawStateOverlay(Canvas canvas) {
        if (gameState == GameState.PLAYING) {
            return;
        }

        paint.setColor(Color.argb(130, 0, 0, 0));
        canvas.drawRect(0f, 0f, screenW, screenH, paint);

        paint.setColor(Color.WHITE);
        paint.setTextAlign(Paint.Align.CENTER);

        if (gameState == GameState.MENU) {
            float titleSize = Math.min(screenW, screenH) * 0.11f;
            paint.setTextSize(titleSize);
            paint.setFakeBoldText(true);
            canvas.drawText("Super Rodrigo 2D", screenW / 2f, screenH * 0.36f, paint);

            paint.setTextSize(titleSize * 0.35f);
            paint.setFakeBoldText(false);
            canvas.drawText("Aventura com varios niveis, moedas e inimigos.", screenW / 2f, screenH * 0.45f, paint);
            canvas.drawText("Move-te com < e > e usa JUMP para saltar.", screenW / 2f, screenH * 0.5f, paint);

            float alpha = 0.55f + 0.45f * (float) Math.sin(menuPulse);
            paint.setColor(Color.argb((int) (alpha * 255), 255, 246, 120));
            paint.setTextSize(titleSize * 0.42f);
            canvas.drawText("TOCA PARA COMECAR", screenW / 2f, screenH * 0.63f, paint);
        }

        if (gameState == GameState.LEVEL_COMPLETE) {
            paint.setTextSize(Math.min(screenW, screenH) * 0.1f);
            paint.setFakeBoldText(true);
            canvas.drawText("Nivel COMPLETO", screenW / 2f, screenH * 0.5f, paint);
        }

        if (gameState == GameState.GAME_OVER) {
            paint.setTextSize(Math.min(screenW, screenH) * 0.1f);
            paint.setFakeBoldText(true);
            canvas.drawText("GAME OVER", screenW / 2f, screenH * 0.47f, paint);
            paint.setTextSize(Math.min(screenW, screenH) * 0.048f);
            paint.setFakeBoldText(false);
            canvas.drawText("Toque para reCOMECAR", screenW / 2f, screenH * 0.58f, paint);
        }

        if (gameState == GameState.VICTORY) {
            paint.setTextSize(Math.min(screenW, screenH) * 0.1f);
            paint.setFakeBoldText(true);
            canvas.drawText("VITORIA", screenW / 2f, screenH * 0.45f, paint);
            paint.setTextSize(Math.min(screenW, screenH) * 0.048f);
            paint.setFakeBoldText(false);
            canvas.drawText("Completaste todos os niveis", screenW / 2f, screenH * 0.54f, paint);
            canvas.drawText("Toque para jogar novamente", screenW / 2f, screenH * 0.62f, paint);
        }

        paint.setFakeBoldText(false);
        paint.setTextAlign(Paint.Align.LEFT);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (gameState != GameState.PLAYING) {
            return super.onKeyDown(keyCode, event);
        }

        switch (keyCode) {
            case KeyEvent.KEYCODE_A:
                leftPressed = true;
                leftTapTimer = TAP_MOVE_DURATION;
                return true;
            case KeyEvent.KEYCODE_D:
                rightPressed = true;
                rightTapTimer = TAP_MOVE_DURATION;
                return true;
            case KeyEvent.KEYCODE_W:
            case KeyEvent.KEYCODE_SPACE:
                if (!jumpPressed) {
                    jumpPressed = true;
                }
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_A:
                leftPressed = false;
                return true;
            case KeyEvent.KEYCODE_D:
                rightPressed = false;
                return true;
            case KeyEvent.KEYCODE_W:
            case KeyEvent.KEYCODE_SPACE:
                jumpPressed = false;
                return true;
            default:
                return super.onKeyUp(keyCode, event);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (screenW == 0 || screenH == 0) {
            return true;
        }

        if (event.getActionMasked() == MotionEvent.ACTION_UP
                || event.getActionMasked() == MotionEvent.ACTION_POINTER_UP
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            if (gameState == GameState.MENU) {
                gameState = GameState.PLAYING;
                stateTimer = 0f;
                return true;
            }

            if (gameState == GameState.GAME_OVER || gameState == GameState.VICTORY) {
                restartGame();
                return true;
            }
        }

        if (gameState != GameState.PLAYING) {
            return true;
        }

        boolean left = false;
        boolean right = false;
        boolean jump = false;

        float centerY = screenH - controlCircleRadius - 44f;
        float leftCx = controlCircleRadius + 44f;
        float rightCx = leftCx + controlCircleRadius * 2.35f;
        float jumpCx = screenW - controlCircleRadius - 44f;

        for (int i = 0; i < event.getPointerCount(); i++) {
            float x = event.getX(i);
            float y = event.getY(i);

            if (distanceSq(x, y, leftCx, centerY) <= controlCircleRadius * controlCircleRadius * 1.3f) {
                left = true;
            }
            if (distanceSq(x, y, rightCx, centerY) <= controlCircleRadius * controlCircleRadius * 1.3f) {
                right = true;
            }
            float jumpRadius = controlCircleRadius * 1.1f;
            if (distanceSq(x, y, jumpCx, centerY) <= jumpRadius * jumpRadius * 1.35f) {
                jump = true;
            }
        }

        leftPressed = left;
        rightPressed = right;
        jumpPressed = jump;
        return true;
    }

    private static float distanceSq(float x1, float y1, float x2, float y2) {
        float dx = x1 - x2;
        float dy = y1 - y2;
        return dx * dx + dy * dy;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static class Actor {
        float x;
        float y;
        final float width;
        final float height;

        Actor(float x, float y, float width, float height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        RectF rect() {
            return new RectF(x, y, x + width, y + height);
        }

        boolean intersects(RectF other) {
            return RectF.intersects(rect(), other);
        }
    }

    private static final class Player extends Actor {
        float vx;
        float vy;
        boolean onGround;

        Player(float x, float y, float width, float height) {
            super(x, y, width, height);
        }
    }

    private static final class Enemy extends Actor {
        float vx = -TILE_SIZE * 1.8f;

        Enemy(float x, float y, float width, float height) {
            super(x, y, width, height);
        }

        void update(float dt, Level level) {
            float nextX = x + vx * dt;
            float footY = y + height + 2f;
            float aheadX = nextX + (vx > 0 ? width + 4f : -4f);
            int aheadCol = (int) Math.floor(aheadX / TILE_SIZE);
            int wallCol = (int) Math.floor((nextX + (vx > 0 ? width : 0f)) / TILE_SIZE);
            int topRow = (int) Math.floor(y / TILE_SIZE);
            int bottomRow = (int) Math.floor((y + height - 1f) / TILE_SIZE);
            int footRow = (int) Math.floor(footY / TILE_SIZE);

            boolean wallAhead = false;
            for (int row = topRow; row <= bottomRow; row++) {
                if (level.isSolid(wallCol, row)) {
                    wallAhead = true;
                    break;
                }
            }

            boolean noGroundAhead = !level.isSolid(aheadCol, footRow);
            if (wallAhead || noGroundAhead) {
                vx = -vx;
                return;
            }

            x = nextX;
        }
    }

    private static final class Coin extends Actor {
        Coin(float x, float y, float width, float height) {
            super(x, y, width, height);
        }
    }

    private static final class Level {
        final char[][] tiles;
        final int width;
        final int height;
        int spawnCol;
        int spawnRow;
        final RectF flagRect = new RectF();

        Level(char[][] tiles) {
            this.tiles = tiles;
            this.height = tiles.length;
            this.width = tiles[0].length;
        }

        static Level from(@NonNull String[] rows) {
            int h = rows.length;
            int w = rows[0].length();
            char[][] tiles = new char[h][w];
            Level level = new Level(tiles);

            for (int row = 0; row < h; row++) {
                String source = rows[row];
                for (int col = 0; col < w; col++) {
                    char c = source.charAt(col);
                    if (c == 'P') {
                        level.spawnCol = col;
                        level.spawnRow = row;
                        c = '.';
                    } else if (c == 'F') {
                        float left = col * TILE_SIZE + TILE_SIZE * 0.2f;
                        float top = row * TILE_SIZE - TILE_SIZE * 2f;
                        level.flagRect.set(left, top, left + TILE_SIZE * 0.18f, row * TILE_SIZE + TILE_SIZE);
                        c = '.';
                    }
                    tiles[row][col] = c;
                }
            }
            return level;
        }

        char get(int col, int row) {
            if (row < 0 || row >= height || col < 0 || col >= width) {
                return '#';
            }
            return tiles[row][col];
        }

        boolean isSolid(int col, int row) {
            return get(col, row) == '#';
        }
    }

    private static final class LevelData {
        static final List<LevelSpec> LEVELS = new ArrayList<>();

        static {
            LEVELS.add(new LevelSpec(new String[]{
                    "................................................................",
                    "................................................................",
                    "................................................................",
                    ".....................C..........................................",
                    "..............###.......................E.......................",
                    ".....P............................###...........C...............",
                    "########......####............###########...............###.....",
                    "..............####..............................................",
                    "......................C.................................F.......",
                    "###############################################...##############"
            }));

            LEVELS.add(new LevelSpec(new String[]{
                    "................................................................",
                    "................................................................",
                    ".............................................C..................",
                    "..............###.............###...............................",
                    ".....P....................E....................###..............",
                    "##########......................######.....................C....",
                    "..........####.........................####.....................",
                    "....................C...........................................",
                    "......................E.........................###........F....",
                    "##############################################....##############"
            }));

            LEVELS.add(new LevelSpec(new String[]{
                    "................................................................",
                    "................................................................",
                    "............C...................................................",
                    "......###.................E.....................C...............",
                    "..................####....................###...................",
                    "...P.................................................E..........",
                    "#########.......####...........####.............................",
                    "....................C...............####....................F...",
                    ".................E.............................C................",
                    "###############################################...##############"
            }));
        }

        private LevelData() {
        }

        static final class LevelSpec {
            final String[] rows;

            LevelSpec(String[] rows) {
                this.rows = rows;
            }
        }
    }
}
