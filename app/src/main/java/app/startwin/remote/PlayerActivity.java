package app.startwin.remote;

import android.app.Activity;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Toast;
import java.util.ArrayList;
import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;

/** Full-screen player for the stream the receiver offers. */
public class PlayerActivity extends Activity {
    private LibVLC vlc;
    private MediaPlayer player;
    private VLCVideoLayout video;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        video = new VLCVideoLayout(this);
        setContentView(video);
    }

    @Override protected void onStart() {
        super.onStart();
        ArrayList<String> options = new ArrayList<>();
        options.add("--rtsp-tcp");
        vlc = new LibVLC(this, options);
        player = new MediaPlayer(vlc);
        player.attachViews(video, null, false, false);
        player.setEventListener(event -> {
            if (event.type == MediaPlayer.Event.EncounteredError)
                runOnUiThread(() -> Toast.makeText(this, "مقدرتش أشغل البث: " + getIntent().getData(), Toast.LENGTH_LONG).show());
        });
        Media media = new Media(vlc, getIntent().getData());
        media.addOption(":network-caching=1500");
        player.setMedia(media);
        media.release();
        player.play();
    }

    @Override protected void onStop() {
        player.setEventListener(null);
        player.stop();
        player.detachViews();
        player.release();
        vlc.release();
        super.onStop();
    }
}
