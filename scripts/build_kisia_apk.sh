#!/bin/bash
# Сборка tv-kisia APK вручную (без Gradle): aapt2 + ecj + d8 + apksigner
set -e
cd /home/z/my-project/tv-kisia

BT=/home/z/my-project/android-sdk/bt34/android-14
PLATFORM=/home/z/my-project/android-sdk/plat34/android-34/android.jar
ECJ=/home/z/my-project/android-sdk/ecj.jar
OUT=build
rm -rf $OUT
mkdir -p $OUT/classes $OUT/compiled

echo "== 1. aapt2 compile =="
$BT/aapt2 compile --dir res -o $OUT/res.zip

echo "== 2. aapt2 link =="
$BT/aapt2 link -o $OUT/base.apk \
  -I "$PLATFORM" \
  --manifest AndroidManifest.xml \
  --java $OUT/gen \
  --auto-add-overlay \
  -A assets \
  $OUT/res.zip
ls -la $OUT/base.apk

echo "== 3. ecj compile =="
java -jar $ECJ -nowarn \
  -source 8 -target 8 \
  -encoding UTF-8 \
  -cp "$PLATFORM" \
  -d $OUT/compiled \
  $OUT/gen/com/kisia/tv/R.java \
  src/com/kisia/tv/LeoSearchServer.java \
  src/com/kisia/tv/MainActivity.java

echo "== 4. d8 dex =="
$BT/d8 --release --lib "$PLATFORM" --min-api 21 \
  --output $OUT \
  $(find $OUT/compiled -name '*.class')

echo "== 5. package =="
cd $OUT
cp base.apk unsigned.apk
zip -q unsigned.apk classes.dex 2>/dev/null || (zip -q -j unsigned.apk classes.dex)
# zip -j кладёт classes.dex в корень APK
cd ..
ls -la $OUT/unsigned.apk

echo "== 6. zipalign =="
$BT/zipalign -f 4 $OUT/unsigned.apk $OUT/aligned.apk

echo "== 7. keystore + sign =="
if [ ! -f $OUT/kisia.keystore ]; then
  keytool -genkeypair -keystore $OUT/kisia.keystore -storepass kisiatv123 -keypass kisiatv123 \
    -alias kisiatv -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=KISIA TV, OU=Home, O=Ekaterina Leopoldovna, L=Moscow, C=RU"
fi
$BT/apksigner sign --ks $OUT/kisia.keystore --ks-pass pass:kisiatv123 --key-pass pass:kisiatv123 \
  --out /home/z/my-project/tv-kisia/kisia-tv.apk $OUT/aligned.apk

echo "== 8. verify =="
$BT/apksigner verify --print-certs /home/z/my-project/tv-kisia/kisia-tv.apk | head -4
ls -la /home/z/my-project/tv-kisia/kisia-tv.apk
echo "DONE: $(realpath /home/z/my-project/tv-kisia/kisia-tv.apk)"
