# H17 · Recuperación y orden de reportes en Android

Pixel 6 emulado, Android 14 (API 34). La app de prueba `org.astian.suite.maps.e13` usa el flujo de reportes de la interfaz del teléfono con un servidor HTTP/SSE local. El servidor interrumpe conexiones, retiene respuestas y controla el orden de los eventos.

Las 8 pruebas instrumentadas pasaron. La compilación de depuración y las suites unitarias de `core` y `app` finalizaron sin fallos.

## Comprobaciones

| Escenario | Resultado comprobado |
| --- | --- |
| Corte con reportes en el mapa | El aviso de datos desactualizados aparece. Los reportes vencidos salen durante el corte. |
| Reconexión SSE | Un GET reconcilia la retirada ocurrida durante el corte. Un evento demorado anterior al `serverTime` del GET no recupera el reporte. |
| Reintentos | Se midieron intervalos de 2310 y 4871 ms para GET y de 2407 y 4491 ms para SSE. El último intento fallido queda separado de la última descarga correcta. |
| Respuestas y eventos reordenados | La confirmación más reciente prevalece incluso dentro del mismo milisegundo. Una retirada explícita sigue vigente aunque lleguen un evento y una respuesta GET antiguos. |
| Filas malformadas | Los elementos válidos de la misma respuesta se aplican y se conserva el reporte previo cuya fila está dañada. |
| Cambio de zona y desactivación de comunidad | Se cancelan el GET y el flujo anterior. La respuesta pendiente no llena la lista y se detienen los intentos hasta reactivar comunidad. |
| Localización | Android resuelve el aviso de reportes y los textos del trayecto en las 24 variantes de recursos. Los 23 textos de preparación conservan sus parámetros. |
| Android Auto | El servicio de Android Auto dibuja el mapa y su atribución en la superficie proyectada del host simulado durante la transición día, noche y día. Los avisos comunitarios en el coche corresponden a E14. |
| Preparación del trayecto | El diálogo del teléfono muestra cobertura parcial y permite continuar con conexión. La plantilla de Android Auto ofrece la misma acción y reserva la descarga para el coche estacionado. Una descarga completa permite calcular la ruta y dibujar ambas superficies en modo avión. |

## Orden de los cambios

Cada alta, confirmación o corrección se ordena por el `updatedAt` original, con su precisión completa. Un GET aplica la ausencia de un ID hasta su `serverTime` cuando se pueden identificar todas las filas. Los cambios más recientes se conservan. Si una fila tiene un ID pero su contenido está dañado, ese ID cuenta como observado. Si alguna fila carece de un ID legible, ese GET aplica los elementos válidos y deja pendiente la reconciliación de ausencias.

Una retirada explícita, incluida una eliminación en Realtime, termina el ID durante la sesión. El servidor SSE puede enviar en la retirada el `updatedAt` que tenía el reporte antes de eliminarlo. Un GET atrasado y un evento con una versión posterior a ese valor pueden representar estados anteriores a la retirada.

## Reproducción

Los comandos se ejecutan desde `apps/android`.

```bash
./gradlew --offline :core:testDebugUnitTest :app:testDebugUnitTest \
  :app:assembleDebug :app:assembleDebugAndroidTest \
  -PappId=org.astian.suite.maps.e13 -PplayStore=false

adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r \
  -e class org.astian.suite.maps.ui.community.IncidentRecoveryDeviceTest,org.astian.suite.maps.car.CarNightModeDeviceTest,org.astian.suite.maps.offline.RegionDownloadDeviceTest#e18PhoneShowsPartialCoverageAndOffersOnlineContinuation,org.astian.suite.maps.offline.RegionDownloadDeviceTest#e18CompletesOnlyMissingPartsAndRendersAndRoutesInAirplaneMode \
  org.astian.suite.maps.e13.test/androidx.test.runner.AndroidJUnitRunner
```
