package ao.workdigital.foco;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.CameraInfo;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.video.FallbackStrategy;
import androidx.camera.video.MediaStoreOutputOptions;
import androidx.camera.video.PendingRecording;
import androidx.camera.video.Quality;
import androidx.camera.video.QualitySelector;
import androidx.camera.video.Recorder;
import androidx.camera.video.Recording;
import androidx.camera.video.VideoCapture;
import androidx.camera.video.VideoRecordEvent;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.List;

/**
 * Foco - Câmara e Teleprompter (versão nativa).
 * Grava vídeo com a câmara do Android (CameraX), sem WebView.
 * O vídeo é guardado em Movies/Foco. O texto do teleprompter fica
 * por cima do ecrã e não entra no ficheiro gravado.
 */
public class MainActivity extends AppCompatActivity {

    private static final int REQ_PERMS = 100;

    private PreviewView previewView;
    private Button btnCamera, btnRecord, btnPause, btnStop, btnFlip, btnScroll;
    private TextView txtStatus, txtTimer, txtPrompter;
    private EditText editScript;
    private ScrollView scrollScript;
    private SeekBar seekSpeed;
    private Spinner spinnerQuality;
    private TextView txtQualityEstimate;
    private final ArrayList<Quality> qualityOptions = new ArrayList<>();
    private Quality selectedQuality = Quality.SD;
    private boolean updatingQuality = false;

    private ProcessCameraProvider cameraProvider;
    private VideoCapture<Recorder> videoCapture;
    private Recording recording;
    private boolean useFront = true;
    private boolean paused = false;
    private boolean cameraOn = false;
    private boolean scrolling = false;
    private Runnable afterPerms;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private long startMs = 0;
    private long pausedAccum = 0;
    private long pauseStartedAt = 0;

    private final Runnable timerTick = new Runnable() {
        @Override
        public void run() {
            if (recording != null && !paused) {
                long s = (System.currentTimeMillis() - startMs - pausedAccum) / 1000;
                txtTimer.setText(String.format(Locale.US, "%02d:%02d", s / 60, s % 60));
            }
            handler.postDelayed(this, 300);
        }
    };

    private final Runnable scrollTick = new Runnable() {
        @Override
        public void run() {
            if (scrolling) {
                scrollScript.scrollBy(0, 1 + seekSpeed.getProgress());
            }
            handler.postDelayed(this, 30);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        previewView = findViewById(R.id.previewView);
        btnCamera = findViewById(R.id.btnCamera);
        btnRecord = findViewById(R.id.btnRecord);
        btnPause = findViewById(R.id.btnPause);
        btnStop = findViewById(R.id.btnStop);
        btnFlip = findViewById(R.id.btnFlip);
        btnScroll = findViewById(R.id.btnScroll);
        txtStatus = findViewById(R.id.txtStatus);
        txtTimer = findViewById(R.id.txtTimer);
        txtPrompter = findViewById(R.id.txtPrompter);
        editScript = findViewById(R.id.editScript);
        scrollScript = findViewById(R.id.scrollScript);
        seekSpeed = findViewById(R.id.seekSpeed);
        spinnerQuality = findViewById(R.id.spinnerQuality);
        txtQualityEstimate = findViewById(R.id.txtQualityEstimate);

        spinnerQuality.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                if (updatingQuality || position < 0 || position >= qualityOptions.size()) return;
                Quality chosen = qualityOptions.get(position);
                if (chosen != selectedQuality) {
                    selectedQuality = chosen;
                    updateQualityEstimate();
                    if (cameraOn && recording == null) startCamera();
                }
            }
            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });

        btnCamera.setOnClickListener(v -> ensurePermissionsThen(this::startCamera));
        btnRecord.setOnClickListener(v -> startRecording());
        btnPause.setOnClickListener(v -> togglePause());
        btnStop.setOnClickListener(v -> stopRecording());
        btnFlip.setOnClickListener(v -> {
            useFront = !useFront;
            if (cameraOn) startCamera();
        });

        findViewById(R.id.btnApplyScript).setOnClickListener(v -> {
            String t = editScript.getText().toString().trim();
            if (!t.isEmpty()) txtPrompter.setText(t);
            scrollScript.scrollTo(0, 0);
        });
        btnScroll.setOnClickListener(v -> {
            scrolling = !scrolling;
            btnScroll.setText(scrolling ? "Parar texto" : "Rolar texto");
        });

        setButtons(false, false);
        setStatus("Toca em Iniciar câmara");
        handler.post(timerTick);
        handler.post(scrollTick);
    }

    // ---------- Permissões ----------

    private String[] neededPermissions() {
        ArrayList<String> list = new ArrayList<>();
        list.add(Manifest.permission.CAMERA);
        list.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            list.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        return list.toArray(new String[0]);
    }

    private boolean has(String permission) {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void ensurePermissionsThen(Runnable action) {
        boolean all = true;
        for (String p : neededPermissions()) {
            if (!has(p)) { all = false; break; }
        }
        if (all) {
            action.run();
            return;
        }
        afterPerms = action;
        requestPermissions(neededPermissions(), REQ_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int code, @NonNull String[] perms, @NonNull int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_PERMS) return;
        if (!has(Manifest.permission.CAMERA)) {
            afterPerms = null;
            setStatus("Permissão da câmara necessária");
            Toast.makeText(this, "Permite a Câmara nas definições do Foco.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!has(Manifest.permission.RECORD_AUDIO)) {
            Toast.makeText(this, "Sem permissão do microfone, o vídeo grava sem som.", Toast.LENGTH_LONG).show();
        }
        if (afterPerms != null) {
            Runnable r = afterPerms;
            afterPerms = null;
            r.run();
        }
    }

    // ---------- Câmara ----------

    private void startCamera() {
        setStatus("A abrir a câmara…");
        final ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                cameraProvider = future.get();

                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());

                CameraSelector selector = useFront
                        ? CameraSelector.DEFAULT_FRONT_CAMERA
                        : CameraSelector.DEFAULT_BACK_CAMERA;
                if (!cameraProvider.hasCamera(selector)) {
                    useFront = !useFront;
                    selector = useFront
                            ? CameraSelector.DEFAULT_FRONT_CAMERA
                            : CameraSelector.DEFAULT_BACK_CAMERA;
                }

                List<CameraInfo> matchingCameras = selector.filter(cameraProvider.getAvailableCameraInfos());
                if (matchingCameras.isEmpty()) throw new IllegalStateException("Câmara indisponível");

                List<Quality> supported = QualitySelector.getSupportedQualities(
                        matchingCameras.get(0), VideoCapture.class);

                qualityOptions.clear();
                Quality[] preferred = {Quality.UHD, Quality.FHD, Quality.HD, Quality.SD};
                ArrayList<String> labels = new ArrayList<>();

                for (Quality q : preferred) {
                    if (supported.contains(q)) {
                        qualityOptions.add(q);
                        if (q == Quality.UHD) labels.add("4K (2160p)");
                        else if (q == Quality.FHD) labels.add("Alta (1080p)");
                        else if (q == Quality.HD) labels.add("Equilibrada (720p)");
                        else labels.add("Económica (480p)");
                    }
                }

                if (qualityOptions.isEmpty()) throw new IllegalStateException("Qualidade não suportada");
                if (!qualityOptions.contains(selectedQuality)) selectedQuality = qualityOptions.get(qualityOptions.size() - 1);

                updatingQuality = true;
                ArrayAdapter<String> adapter = new ArrayAdapter<>(
                        this, android.R.layout.simple_spinner_item, labels);
                adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
                spinnerQuality.setAdapter(adapter);
                spinnerQuality.setSelection(qualityOptions.indexOf(selectedQuality));
                updatingQuality = false;
                updateQualityEstimate();

                Recorder recorder = new Recorder.Builder()
                        .setQualitySelector(QualitySelector.from(selectedQuality))
                        .build();
                videoCapture = VideoCapture.withOutput(recorder);

                cameraProvider.unbindAll();
                cameraProvider.bindToLifecycle(this, selector, preview, videoCapture);

                cameraOn = true;
                btnCamera.setText("Reiniciar câmara");
                setButtons(true, false);
                setStatus("Câmara pronta");
            } catch (Exception e) {
                cameraOn = false;
                setButtons(false, false);
                setStatus("Erro na câmara: " + e.getMessage());
            }
        }, ContextCompat.getMainExecutor(this));
    }

    // ---------- Gravação ----------

    @SuppressLint("MissingPermission")
    private void startRecording() {
        if (videoCapture == null || recording != null) return;

        String name = "foco-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/Foco");
        }

        MediaStoreOutputOptions options = new MediaStoreOutputOptions.Builder(
                getContentResolver(), MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                .setContentValues(values)
                .build();

        PendingRecording pending = videoCapture.getOutput().prepareRecording(this, options);
        if (has(Manifest.permission.RECORD_AUDIO)) {
            pending = pending.withAudioEnabled();
        }

        txtTimer.setText("00:00");
        setButtons(true, true);
        setStatus("A iniciar a gravação…");

        recording = pending.start(ContextCompat.getMainExecutor(this), event -> {
            if (event instanceof VideoRecordEvent.Start) {
                startMs = System.currentTimeMillis();
                pausedAccum = 0;
                paused = false;
                setStatus("A gravar");
            } else if (event instanceof VideoRecordEvent.Finalize) {
                VideoRecordEvent.Finalize fin = (VideoRecordEvent.Finalize) event;
                recording = null;
                paused = false;
                btnPause.setText("Pausar");
                setButtons(cameraOn, false);
                if (fin.hasError()) {
                    setStatus("Erro ao guardar (código " + fin.getError() + ")");
                } else {
                    setStatus("Guardado em Movies/Foco");
                    Toast.makeText(this, "Vídeo guardado em Movies/Foco", Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private void togglePause() {
        if (recording == null) return;
        if (!paused) {
            recording.pause();
            paused = true;
            pauseStartedAt = System.currentTimeMillis();
            btnPause.setText("Retomar");
            setStatus("Em pausa");
        } else {
            recording.resume();
            paused = false;
            pausedAccum += System.currentTimeMillis() - pauseStartedAt;
            btnPause.setText("Pausar");
            setStatus("A gravar");
        }
    }

    private void stopRecording() {
        if (recording != null) {
            recording.stop();
            setStatus("A guardar…");
        }
    }

    // ---------- Interface ----------

    private void setButtons(boolean cameraReady, boolean isRecording) {
        btnRecord.setEnabled(cameraReady && !isRecording);
        btnPause.setEnabled(isRecording);
        btnStop.setEnabled(isRecording);
        btnFlip.setEnabled(cameraReady && !isRecording);
    }

    private void updateQualityEstimate() {
        if (txtQualityEstimate == null) return;
        if (selectedQuality == Quality.UHD)
            txtQualityEstimate.setText("Estimativa: cerca de 60 MB por minuto");
        else if (selectedQuality == Quality.FHD)
            txtQualityEstimate.setText("Estimativa: cerca de 19 MB por minuto");
        else if (selectedQuality == Quality.HD)
            txtQualityEstimate.setText("Estimativa: cerca de 9 MB por minuto");
        else
            txtQualityEstimate.setText("Estimativa: cerca de 4 MB por minuto");
    }

    private void setStatus(String s) {
        txtStatus.setText(s);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (recording != null) {
            recording.stop();
            recording = null;
        }
        super.onDestroy();
    }
}
