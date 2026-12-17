# Native speech engine

The Recordings "sort" feature uses whisper.cpp (MIT licence), built from source by Gradle
(`android/app/src/main/cpp`). Fetch it once before building:

    git clone --depth 1 --branch v1.9.6 https://github.com/ggml-org/whisper.cpp native/whisper.cpp

The speech model (ggml-small-q5_1.bin, about 190 MB) is not in the app: the phone downloads it
from Hugging Face when the user chooses "Set up" on the Recordings page.
