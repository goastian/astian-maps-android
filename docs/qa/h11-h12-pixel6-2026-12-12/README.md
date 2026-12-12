# H11–H12 · Legibilidad y cobertura al conducir

Pixel 6 emulado, Android 14 (API 34), 1080 × 2400 px a 420 dpi. El recorrido sintético de Mónaco usa una maniobra, dos carriles y un aviso de obras servido por HTTP/SSE local. El caso de pantalla pequeña reduce la ventana a 840 × 1866 px. La variante sin detalle vial abre una zona fuera del mapa regional.

## Comprobaciones en el Pixel 6

| Escenario | Comprobación | Capturas |
| --- | --- | --- |
| Conducción guiada y libre | La capa de números de portal se oculta al moverse y se restaura al volver a detenerse. | [Ruta detenida](screens/guided-stopped.png), [ruta en movimiento](screens/guided-moving.png), [libre detenida](screens/free-stopped.png), [libre en movimiento](screens/free-moving.png) |
| Día y noche en vertical | Maniobra, carriles, ruta y posición visibles con el aviso de obras. Abrir y cerrar pasos conserva el encuadre. | [Día sin aviso](screens/portrait-day-clear.png), [día con aviso](screens/portrait-day-alert.png), [reporte](screens/portrait-day-report.png), [pasos de día](screens/portrait-day-steps.png), [noche con aviso](screens/portrait-night-alert.png), [pasos de noche](screens/portrait-night-steps.png) |
| Horizontal con texto a 1,5× y vertical a 1,6× | Alemán en horizontal y francés en vertical. Los controles siguen accesibles y el estado del mapa deja libre el control de pasos en horizontal. | [Alemán con aviso](screens/landscape-large-alert.png), [reporte en horizontal](screens/landscape-large-report.png), [pasos en horizontal](screens/landscape-large-steps.png), [francés con aviso](screens/portrait-large-alert.png) |
| Modo avión | El mapa descargado dibuja carreteras de Mónaco. Fuera de la región se indica que falta el detalle vial y la guía conserva la ruta y el punto de posición. | [Mapa descargado](screens/airplane-downloaded.png), [zona sin detalle vial](screens/airplane-no-detail.png) |
| Pantalla pequeña con texto a 1,45× | Aviso, maniobra, controles y etiqueta de carril comprobados en portugués de Brasil, japonés, chino tradicional y hebreo. | [Portugués](screens/small-pt-alert.png), [japonés](screens/small-ja-alert.png), [chino tradicional](screens/small-zh-alert.png), [hebreo](screens/small-he-alert.png) |

Las seis pruebas instrumentadas pasaron en ejecuciones agrupadas sobre el Pixel 6. La interfaz nueva tiene recursos en las 24 variantes de idioma de la aplicación. Las suites JVM registraron 1.490 pruebas aprobadas y 26 omitidas. Pasaron las 15 de `NavFramingTest` y las 8 de `BottomOverlayTest`. `assembleRelease` generó el APK con R8. El APK release se instaló con `adb install -r` sobre la copia de prueba y `MainActivity` arrancó correctamente en el Pixel 6. El análisis global `lintRelease` reportó errores anteriores a E09, incluidos el permiso de `AudioRecord` y traducciones faltantes de otras pantallas.

## Reproducción

Desde `apps/android`. Los archivos de prueba de Mónaco provienen de OpenStreetMap y se reutilizan de E03. El mapa PMTiles se instala en el directorio de la aplicación de prueba. Los glifos Noto Sans proceden del paquete de fuentes del mapa. La prueba activa el modo avión y restaura la conectividad y el tamaño de pantalla al terminar.

```bash
./gradlew --offline :app:assembleDebug :app:assembleDebugAndroidTest \
  :core:testDebugUnitTest :app:testDebugUnitTest \
  -PappId=org.astian.suite.maps.e09 -PplayStore=false

adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r \
  -e class org.astian.suite.maps.ui.map.NavigationClutterDeviceTest \
  org.astian.suite.maps.e09.test/androidx.test.runner.AndroidJUnitRunner
```

Las capturas de cada escenario se escriben en `/sdcard/Download/astian-e09-*.png`. Las etiquetas de accesibilidad se comprueban con UI Automator. La prueba del encuadre usa las coordenadas de pantalla proyectadas por MapLibre y compara la posición y el zoom antes y después de abrir pasos. Las tolerancias son 24 px por eje y 0,06 niveles de zoom.
