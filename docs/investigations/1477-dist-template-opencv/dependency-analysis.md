# Task 7 - Distribution dependency analysis: can the OpenCV-related jars be removed?

Read-only analysis. No file in `/data/src/jipipe-distribution-files` or `/data/src/jipipe-2` was modified
(only this report was created). Date: 2026-12-11. Analyzed branch: `1477-opencv-retirement` @ `7c12d7f6be`.

## Verdict table

| Jar | Verdict | Evidence |
|---|---|---|
| `IJ-OpenCV-1.2.1.jar` | **REMOVABLE (with caveat)** | Own content: 71 classes `ijopencv.{ij,opencv,examples,utils}` + `META-INF/json/org.scijava.plugin.Plugin`. Class-level consumers of `ijopencv/*`: **none** in `jars/`, `jars/linux64/`, `plugins/`, `lib/` (737 jars scanned). db.xml.gz: from site `IJ-OpenCV-plugins` (NOT Fiji-Latest), listed under the historical filename `jars/IJOpenCV.jar`; **0** db records depend on it. Caveat below. |
| `imagej-opencv-0.1.4.jar` | **REMOVABLE** | 4 classes `net.imagej.opencv.{ImgToMatConverter,MatToImgConverter,ImgToMatVectorConverter,MatVectorToImgConverter}`; compiles against the **modern** `org/bytedeco/opencv/opencv_core/{Mat,MatVector}` (1.5.x API), 4 depends-on `jars/opencv.jar` in db.xml.gz. Class-level consumers: **none found** (no jar references `net/imagej/opencv`). |
| `opencv-3.4.2-1.4.2.jar` | **REMOVABLE** | 1189 classes: `org/bytedeco/javacpp/opencv_*` presets (836), `org/bytedeco/javacpp/presets/opencv_*` (41), `org/opencv/{core,imgproc,...}` (3.4-style). Real class consumers: only `javacv-1.4.2.jar` (references `org/bytedeco/javacpp/opencv_core`, `opencv_calib3d`, `opencv_features2d`, `opencv_flann`, `opencv_highgui`, `opencv_imgcodecs`, `opencv_imgproc`, `opencv_videoio`). No other jar references `org/opencv/` at all. |
| `opencv-3.4.2-1.4.2-{linux-x86,linux-x86_64,macosx-x86_64,windows-x86,windows-x86_64}.jar` (5 natives) | **REMOVABLE** | 0 `.class` entries each; only `org/bytedeco/javacpp/<platform>/...` native/include/share payload for `javacv`/IJ-OpenCV. No consumer evidence (javacpp loads natives by resource path, which only the retired 1.4.2 stack would request). |
| `javacpp-1.4.2.jar` | **KEEP** | Real bytecode consumers: `ffmpeg-6.1.1-1.5.10.jar` (233/234 classes reference `org/bytedeco/javacpp/*` members), `openblas-0.3.26-1.5.10.jar` (15/16 classes), `plugins/H5J_Loader_Plugin-1.1.5.jar` (`BytePointer`, `DoublePointer`, `PointerPointer` in `FFMpegLoader` etc.), `plugins/clij2-fft_-2.2.0.15.jar` (`Loader` in `clij2fftWrapper`). db.xml.gz: 9 records declare `dependency filename="jars/javacpp.jar"` including FFmpeg and OpenBLAS. Caveat: see "javacpp/FFmpeg/OpenBLAS inconsistency" - 1.4.2 does **not** match the 1.5.10 consumers, but it is the only javacpp jar shipped (no `javacpp-1.5.x.jar` in any template). |
| `bytelist-1.0.15.jar` | **REMOVABLE** | Own content: a single class `org/jruby/util/ByteList.class`. DB metadata: 1 dependent, `jruby-core-9.1.17.0.jar`. **Bytecode check: 0 jars** in the template contain a `Method`/`Field`/`class` constant for `org/jruby/util/ByteList` (jruby-core only carries the string `org.jruby.util.ByteList` in its embedded Maven metadata manifest). JRuby does not use this as a runtime dependency in this distribution. Side note: bytelist is a *javacpp support library* only in the sense that javacpp uses a bytelist fork internally for native string bytes; the shipped 1.4.2 runtime has its own `org.bytedeco.javacpp.BytePointer` and does not reference `org.jruby.util.ByteList`. |
| `scijava-ops-opencv-1.0.1-SNAPSHOT.jar` | **REMOVABLE (with caveat)** | Pathological: only 2 classes (`MatCopier`, `OpenCVDescriptors`, both **empty stubs**) plus a 659 KB generated `ops.yaml` whose `source:` entries point at the **modern 1.5.x** API (`org.bytedeco.opencv.opencv_core.*` + `org.bytedeco.javacpp.*`) and at `net.imagej.opencv.*` (from imagej-opencv). db.xml.gz site `Fiji-Latest`, depends-on `jars/opencv.jar` (3.4.2) + `jars/javacpp.jar`. Class-level consumers of `org/scijava/ops/opencv`: **none**; the newest SciJava ops (`META-INF/services/org.scijava.ops.spi.OpCollection` discovery, see note) does not read this jar's services - its two stub classes are not registered as ops in this distribution's `scijava-ops-engine 1.0.1-SNAPSHOT`. Only a POM metadata string of `scijava-ops-ext-parser` mentions the artifactId. |
| **Also found:** `javacv-1.4.2.jar` | **REMOVABLE (not in the brief, but coupled)** | 149 classes, a pure 1.4.2-generation consumer of the whole old stack (`org/bytedeco/javacpp/opencv_*`, and `pom.xml` declares opencv/ffmpeg/flycapture/leptonica/tesseract/... 1.4.2 presets). Class-level consumers of `org/bytedeco/javacv`: **none**. If it stays, `opencv-3.4.2-1.4.2.jar` etc. cannot be removed cleanly (it holds direct class references). Listed for completeness, outside the requested 11-jar scope. |
| **Also found:** `jars/linux64/opencv-4.9.0-1.5.10-linux-x86_64.jar` | **ORPHAN (separate decision, not part of the retirement)** | 30 MB platform jar containing only `META-INF/versions/9/module-info.class`; its Java API comes from a `opencv-4.9.0-1.5.10.jar` that is **not** shipped. **No jar in any of the three templates references `org/bytedeco/opencv/`.** An orphan already, independent of #1477. |

**Consumer count summary:** 4 real jars consume `org/bytedeco/javacpp` (FFmpeg, OpenBLAS, H5J_Loader_Plugin,
clij2-fft); 0 jars consume `ijopencv`, `org/opencv/core` (besides javacv), `net/imagej/opencv`,
`org/scijava/ops/opencv`, or `org/jruby/util/ByteList`. Only `javacv-1.4.2.jar` consumes `opencv-3.4.2-1.4.2`.

## Why the answer is not simply "delete all 11"

Two couplings keep this from a clean 11-jar deletion:

1. **javacpp is shared infrastructure for FFmpeg and OpenBLAS**, not OpenCV-only. Deleting it breaks
   `ffmpeg-6.1.1-1.5.10.jar` and `openblas-0.3.26-1.5.10.jar` (and two ImageJ plugins). db.xml.gz declares
   these dependencies explicitly.
2. **The shipped versions are inconsistent in the template's current state.** The template ships
   **javacpp 1.4.2** but **FFmpeg/OpenBLAS/opencv-native 1.5.10**. Empirically *verified*:

   ```
   $ javac/normal run with classpath javacpp-1.4.2.jar + openblas-0.3.26-1.5.10.jar (+ linux64 native)
   FAIL: java.lang.NoSuchMethodError: 'boolean org.bytedeco.javacpp.Loader.checkVersion(java.lang.String, java.lang.String)'
   ```
   `Loader.checkVersion(String,String)` exists in javacpp 1.5.x and is absent in `javacpp-1.4.2.jar`
   (`javap -p ... Loader | grep -c checkVersion` -> `0`), and the 1.5.10 OpenBLAS preset class references
   exactly that method. So: either the template is missing a `javacpp-1.5.x.jar` (present in the upstream
   Fiji update site but absent in the template), or FFmpeg/OpenBLAS are broken in the template already.
   **This pre-exists the retirement and is out of the OpenCV scope**, but it means javacpp 1.4.2's status
   ("KEEP") is "KEEP as the only javacpp, while a proper javacpp-1.5.x replacement is a separate item".

## Method (reproducible)

Repo: `/data/src/jipipe-distribution-files` (git @ `69896721`). Template roots:
- linux-x64: `/data/src/jipipe-distribution-files/scripts/dist-templates/linux-x64`
- win-x64: `.../win-x64`
- macos-arm64: `.../macos-arm64/JIPipe.app/Contents/Resources/Fiji` (macOS app layout, no top-level `jars/`)

1. **Jar set diff between templates**
   ```bash
   cd scripts/dist-templates
   ls linux-x64/jars | sort > /tmp/lx; ls win-x64/jars | sort > /tmp/wx
   ls macos-arm64/JIPipe.app/Contents/Resources/Fiji/jars | sort > /tmp/mx
   diff /tmp/lx /tmp/wx ; diff /tmp/lx /tmp/mx
   ```
2. **Class/package content per candidate**
   ```bash
   for j in IJ-OpenCV-1.2.1 imagej-opencv-0.1.4 opencv-3.4.2-1.4.2 javacpp-1.4.2 bytelist-1.0.15 scijava-ops-opencv-1.0.1-SNAPSHOT; do
     unzip -l "$j.jar"  | awk '{print $4}' | grep '\.class$' | sed 's#/[^/]*$##' | sort | uniq -c | sort -rn | head
     unzip -l "$j.jar" | grep -E 'META-INF/(services|json|.*Plugin|MANIFEST)'
   done
   ```
3. **Reference scan (all jars, all dirs)** - constant-pool `strings` scan for candidate packages
   ```bash
   cd linux-x64 && find jars jars/linux64 plugins lib -name '*.jar' | sort > /tmp/jars.txt   # 737 jars
   for j in $(cat /tmp/jars.txt); do
     case "$(basename $j)" in IJ-OpenCV-1.2.1.jar|imagej-opencv-0.1.4.jar|opencv-3.4.2-1.4.2*.jar|javacpp-1.4.2.jar|bytelist-1.0.15.jar|scijava-ops-opencv-1.0.1-SNAPSHOT.jar) continue;; esac
     h=$(unzip -p "$j" 2>/dev/null | strings | grep -oE 'org[/.]bytedeco[/.]javacpp[/.]opencv[a-z_0-9]*|org[/.]bytedeco[/.]opencv[a-z_0-9/]*|org[/.]opencv[/.][A-Za-z_0-9]+|ijopencv[/.][A-Za-z_0-9]+|org[/.]jruby[/.]util[/.]ByteList|org/scijava/ops/opencv[A-Za-z_/]*' | sort -u)
     [ -n "$h" ] && echo "$j :: $h"
   done
   ```
   Note: inside the `execute` code-mode shell the heredoc-style `while read` loops lost stdin; `for j in $(find ...)`
   was used for the drill-downs.
4. **Promote strings to real references** - constant-pool `Class`/`Method`/`Field` entries via javap:
   ```bash
   # real member refs to javacpp in each candidate consumer
   javap -c -p -cp ffmpeg-6.1.1-1.5.10.jar:<class dir> <class> \
     | grep -oE '// (Method|Field|class|InterfaceMethod) org/bytedeco/javacpp/[A-Za-z0-9_$]+'
   # per-jar class hit count: 233/234 ffmpeg classes, 15/16 openblas classes, 4 H5J classes, 1 clij2-fft class
   javap -c -p "$c" | grep -oE '// (Method|Field|class|InterfaceMethod) org/bytedeco/javacpp/[A-Za-z0-9_$]+'
   ```
   The key discriminator: the NaiveConstantPool `strings` hit for `org/bytedeco/javacpp` inside the 1.5.10
   classes is only a real dependency in `.../global/*` and `.../presets/*` static initializers; the dozens of
   entries in `org/bytedeco/ffmpeg/**` are drag from generated `@Properties(target=...)` annotations that
   reference `org.bytedeco.javacpp.tools.InfoMap`, which is never executed. Confirmed: no 1.5.10 class
   PC-relocation can resolve the 1.4.2-only method, and `Loader.load()` exists in both.
5. **Own service declarations**
   ```bash
   unzip -p <jar> META-INF/json/org.scijava.plugin.Plugin
   ```
   IJ-OpenCV and imagej-opencv carry `META-INF/json/org.scijava.plugin.Plugin` (osgi/legacy plugin-index).
   The others carry no imagej services. No third-party jar declares classes from a removed jar
   (candidate classes are only named in db.xml.gz and in `scijava-ops-opencv`'s own `ops.yaml`).
6. **db.xml.gz / update-site plumbing**
   ```bash
   zcat scripts/dist-templates/linux-x64/db.xml.gz > /tmp/db.xml
   python3 - <<'PY'
   import re
   x=open('/tmp/db.xml').read()
   for m in re.finditer(r'<plugin ([^>]*)>(.*?)</plugin>', x, re.S):
       attrs=m.group(1); fn=re.search(r'filename="([^"]+)"',attrs).group(1)
       main=re.search(r'update-site="([^"]+)"',attrs).group(1)
       print(fn, main, re.findall(r'<dependency filename="([^"]+)"',m.group(2)))
   PY
   ```
7. **JIPipe side**
   ```bash
   cd /data/src/jipipe-2
   grep -rE 'org\.bytedeco|org\.opencv|import\s+(org\.bytedeco|org\.opencv)' --include='*.java' .   # no imports
   grep -rn -iE 'bytedeco|javacpp|opencv' --include=pom.xml .                                     # none
   for d in $(ls -d */target/classes plugins/*/target/classes); do
     grep -rlE 'org/bytedeco|Lorg/opencv|org/opencv/' "$d"; done                                  # none (27 module dirs)
   ```
   Similarly for `*/target/test-classes` and `*/src/test` resources: none.

## Template jar-set differences (linux-x64 vs win-x64 vs macos-arm64)

**The 11 candidate jars are identical in all three templates** (same file names; check with `find`):

| | linux-x64 | win-x64 | macos-arm64 |
|---|---|---|---|
| `jars/` layout | top-level `jars/` (602 entries) | top-level `jars/` (602 entries) | `JIPipe.app/Contents/Resources/Fiji/jars/` (603) |
| OpenCV candidates present | yes, 11 jars | yes, 11 jars | yes, 11 jars |
| `jars/*.jar` diff vs linux-x64 | - | `linux64/` <-> `win64/` native subdir only | `linux64/` -> `macos-arm64/` + `macosx/`; macOS app layout |
| non-jar differences | `jars/linux64/` (ffmpeg/openblas/opencv-4.9 natives, javafx-*linux, jogl/gluegen natives) | `jars/win64/` equivalents | macOS equivalents |

Conclusion: any deletion decision must be repeated for all three (or better, in the source-of-truth that
generates them and in db.xml.gz; see Recommendation).

## db.xml.gz / update-site findings

- `db.xml.gz` is present only at the template root (linux-x64 root; same gzipped XML). It is the Fiji
  `db.xml.gz` used by the ImageJ updater; the new jaunch configs (`jaunch/config/fiji-new.toml`) contain a
  launch step `apply-update` ("Apply pending updates before launching Fiji"), so the updater *can* run.
- Update sites declared include **`IJ-OpenCV-plugins` -> https://sites.imagej.net/IJ-OpenCV/ (official)**
  and `Fiji-Latest`, `clij`, `clij2`, `Multi-Template-Matching`, ...
- Records that **pin the candidates**:
  - `jars/javacpp-1.4.2.jar` - site `IJ-OpenCV-plugins`; 0 deps.
  - `jars/opencv-3.4.2-1.4.2.jar` (+ linux-x86, linux-x86_64, macosx-x86_64, windows-x86, windows-x86_64) -
    site `IJ-OpenCV-plugins`; depend on `jars/javacpp.jar`.
  - `jars/javacv-1.4.2.jar` - site `IJ-OpenCV-plugins`; depends on `jars/opencv.jar`, `jars/javacpp.jar`.
  - `jars/IJ-OpenCV-1.2.1.jar` - site `IJ-OpenCV-plugins`; historically filed as `jars/IJOpenCV.jar`; depends on
    `jars/scijava-common.jar`, `jars/opencv.jar`, `jars/javacpp.jar`, `jars/ij.jar`. This record still exists
    as `jars/IJOpenCV.jar` with **0 dependents**.
  - `jars/imagej-opencv-0.1.4.jar` - site `Fiji-Latest`; depends on `jars/scijava-common.jar`, `jars/imglib2.jar`,
    `jars/opencv.jar`, `jars/javacpp.jar`.
  - `jars/scijava-ops-opencv-1.0.1-SNAPSHOT.jar` - site `Fiji-Latest`; depends on `jars/opencv.jar`, `jars/javacpp.jar`.
  - `jars/bytelist-1.0.15.jar` - site `Fiji-Latest`; depends on `jars/jcodings.jar`.
  - Plus modern records (Fiji-Latest, 0 deps): `jars/{linux64,win64,macos64,macos-arm64,linux-arm64}/opencv-4.9.0-1.5.10-*.jar`.
- **Consequence:** the updater sees these records and can re-download jars the template no longer ships (or
  mark the install "incomplete"). **If the jars are deleted, db.xml.gz must be regenerated** so these records
  are gone (or the `IJ-OpenCV-plugins` site disabled). Note that the update-site record `IJ-OpenCV-plugins`
  itself can stay; no plugin in the template depends on it except JIPipe's own *declared* dependency (below).

## JIPipe-side confirmations

- `1477-opencv-retirement` @ `7c12d7f6be`: **no** `org.bytedeco`/`org.opencv` imports, no `pom.xml` bytedeco
  entry, and **no built class** in `*/target/classes` or `plugins/*/target/classes` referencing them (27
  module dirs checked). Test classes and test resources: none.
- One live *declaration* remains, not a library use: `plugins/jipipe-plugin-ij-multi-template-matching/.../MultiTemplateMatchingPlugin.java:116`
  declares `JIPipeImageJUpdateSiteDependency("IJ-OpenCV-plugins", "https://sites.imagej.net/IJ-OpenCV/")` -
  the Multi-Template-Matching **ImageJ** plugin needs it, not JIPipe (`MultiTemplateMatchingAlgorithm` is
  Java-only). Leave it.
- Launcher tests are safe: `jipipe-launcher/.../SearchNodesRankingTest.retiredOpencvIdsDoNotResurfaceInSearch`
  explicitly `assumeTrue` that `org.hkijena.jipipe.plugins.opencv.OpenCvPlugin` is absent - it now runs. Its
  comment says the retire "happened in #1477"; the golden-set change (untracked in `git status`, by the branch)
  re-points the `ipaining` typo to `ij1-inpaint-telea2d`/`ij1-inpaint-ns2d`. `SystemPatternTemplatesTest`
  mentions retired ids only in a javadoc.

## Ambiguous findings (reported, not guessed)

1. **Multi-Template-Matching Jython scripts import the old 1.4.2 API.** All three templates ship
   `scripts/Plugins/Multi-Template-Matching/{Compute_ScoreMap,Template_Matching_Image,Template_Matching_Folder,
   Template_Matching_ListImage,Crop_Roi_ToStack}.py`; the first two begin
   `from org.bytedeco.javacpp.opencv_imgproc import threshold, CV_THRESH_TOZERO` and
   `from org.bytedeco.javacpp.opencv_core import Mat, Scalar, subtract` (the *1.4.2* `javacpp.opencv_*`
   layout, which is what `opencv-3.4.2-1.4.2.jar` provides). No Multi-Template-Matching jar is shipped and
   no template file references these scripts, so they are author-provided example scripts run only by a user
   who runs them via the Script Editor. Removing `opencv-3.4.2-1.4.2.jar` would break them *for that path*.
   The JIPipe plugin's Java port does not need them. Decision needed: delete/keep the scripts.
2. **The scijava-ops-opencv `engine.copy` ops** are duplicate names to `scijava-ops-image`; nothing references
   the jar, but the ImageJ updater may still keep the record for Fiji-Latest.
3. **Do we want FFmpeg/OpenBLAS at all?** They are shipped by default in the template; whether they are needed
   (H5J / MTTM / clij2-fft reference javacpp) is not part of this task. Their javacpp dependency *is* real.

## Recommendation for Task 7

**Delete (each template; name in `db.xml.gz` too):**
- `opencv-3.4.2-1.4.2.jar` and its 5 platform jars (`...-linux-x86`, `...-linux-x86_64`,
  `...-macosx-x86_64`, `...-windows-x86`, `...-windows-x86_64`)
- `javacv-1.4.2.jar` (must go with opencv-3.4.2; its only 1.4.2 consumer)
- `IJ-OpenCV-1.2.1.jar` (or `IJOpenCV.jar` if that is the shipped name)
- `imagej-opencv-0.1.4.jar`
- `scijava-ops-opencv-1.0.1-SNAPSHOT.jar`
- `bytelist-1.0.15.jar` (bytecode: no consumer)

**Keep:** `javacpp-1.4.2.jar` - real consumers are FFmpeg 1.5.10 (233 classes), OpenBLAS 1.5.10 (15 classes),
`H5J_Loader_Plugin` (4 classes), `clij2-fft_` (1 class), plus `db.xml.gz` dependencies from those jars.
**Open 1.5.x puzzle (out of the OpenCV scope, but report it):** the template ships javacpp **1.4.2** for
presets compiled against 1.5.10; verified `NoSuchMethodError: Loader.checkVersion(String,String)`. Either ship
`javacpp-1.5.x.jar` (upstream Fiji has it) or drop FFmpeg/OpenBLAS (and their 1.5.10 native jars) - in the
latter case javacpp becomes removable too. This is a separate follow-up, not part of #1477.

**Extra step - update the metadata (required):** after deleting, regenerate `db.xml.gz` (or run the upstream
Fiji `--update` machinery with the IJ-OpenCV-plugins site disabled) so that no records remain for the deleted
files and no records still *depend* on `jars/opencv.jar`. Otherwise the ImageJ updater will re-download the
retired jars. Record to remove: the whole `IJ-OpenCV-plugins` site section (8 historical opencv/javacv/IJOpenCV
records) and the Fiji-Latest files `jars/imagej-opencv-0.1.4.jar`, `jars/scijava-ops-opencv-1.0.1-SNAPSHOT.jar`,
`jars/bytelist-1.0.15.jar`, plus the orphan `jars/linux64/opencv-4.9.0-1.5.10-linux-x86_64.jar` if that is also
dropped.

**Orphan, separate decision:** `jars/linux64/opencv-4.9.0-1.5.10-linux-x86_64.jar` (win/mac equivalents in
their native subdirs) - nothing in any template references `org/bytedeco/opencv`, so it is dead weight now.
**Do NOT delete** the `scripts/Plugins/Multi-Template-Matching/*.py` scripts inside the retirement without a
decision on the Jython example-scripts use (finding 1): they use the old `javacpp.opencv_*` API and fail once
`opencv-3.4.2-1.4.2.jar` is gone. JIPipe itself (source, classes, tests, POMs, launcher test classpath and
fixtures) needs none of the retired jars, already verified on the branch.