package ru.ymuncensored

import android.net.Uri

/**
 * Builds the official SoundCloud widget embed for a user-selected track URL.
 * This does not scrape audio streams or bypass SoundCloud access controls.
 */
internal object SoundCloudEmbed {
    fun html(trackUrl: String): String {
        val encoded = Uri.encode(trackUrl)
        return """
            <!doctype html>
            <html><head>
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <style>html,body,iframe{margin:0;padding:0;width:100%;height:100%;border:0;background:#111}</style>
            </head><body>
              <iframe id="sc" allow="autoplay" scrolling="no"
                src="https://w.soundcloud.com/player/?url=$encoded&auto_play=true&hide_related=true&show_comments=false&show_reposts=false&visual=false"></iframe>
              <script src="https://w.soundcloud.com/player/api.js"></script>
              <script>
                var widget = SC.Widget(document.getElementById('sc'));
                widget.bind(SC.Widget.Events.FINISH, function() {
                  if (window.Krylov && window.Krylov.onSoundCloudEnded) {
                    window.Krylov.onSoundCloudEnded();
                  }
                });
              </script>
            </body></html>
        """.trimIndent()
    }
}
