# Stage 1 offline replay audit

The optional Engine comparison stays outside the Studio application and Gradle source sets. It needs JDK 25, compiled Studio main and test classes, the Studio closure directory, the corresponding compiled Engine with its dependencies, and matching calibrated inputs. Verify shared contracts first. Use the authorized local Engine checkout read-only. The Engine classes precede Studio classes so its actual evaluators and skin implementation load together.

Run from the Studio checkout after the normal offline build. Set `$engine` to the absolute Engine directory, `$files` to the qualified retail extraction and `$clips` to the six calibrated input paths from the design audit. Set `STUDIO_PARITY_MODELS` to the approved AI_Models directory to also exercise each imported character in both domains. This uses the existing nine-character model list and creates temporary calibration fixtures. The correction JSON only lives in memory.

```powershell
$cp="build/replay-audit;build/classes/java/test;$engine/build/classes/java/main;build/classes/java/main;build/resources/main;$engine/build/resources/main;build/posestudio-input/*;$engine/build/libs/libs/*"
$b64=[Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($files))
& "$env:JAVA_HOME/bin/javac.exe" -proc:none -cp $cp -d build/replay-audit tools/posestudio/EngineReplayAudit.java
if($LASTEXITCODE){ throw "Audit compilation failed" }
& "$env:JAVA_HOME/bin/java.exe" "-Djoml.nounsafe=true" "-Dposestudio.gameFilesB64=$b64" -Xmx4g -cp $cp legend.game.posestudio.EngineReplayAudit @clips
if($LASTEXITCODE){ throw "Replay comparison failed" }
```

The fixture supplies identical baseline mappings to both sides. It compares the Engine mapping matrices, visual root shift and grounding after loading Studio JSON. The cases cover a forearm rotation, active and absent root keys, both holds, four strengths and seven key positions. Bow fixtures use joints only. The limits are 0.0002 per matrix element and 0.00001 m per translation component. This isolates correction evaluation from native decoding, activation, rendering, props and final ground skin alignment.

For the independent diagnostic scan set `STUDIO_AUDIT_ROOT` to the workspace containing the six archived clips and `STUDIO_AUDIT_DEEP` to true or false. Run the Gradle task `studioDiagnosticTest --tests '*StageOneAuditTest' --rerun` offline with the same game-files property. The opt-in audit reports elapsed time around analyzeClip including source snapshot creation, excluding rig preparation. Deep sample numbers are quarter-key ticks. Contact observations count repeated witnesses across ticks. They cannot be interpreted as confirmed defects.
