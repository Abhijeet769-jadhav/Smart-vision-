#include <Arduino.h>
#include <Wire.h>
#include <WiFi.h>
#include "esp_camera.h"
#include <esp_system.h>
#include "esp_http_server.h"

#include <Adafruit_VL53L5CX.h>
#include "SparkFunLSM6DSO.h"

// =================================================
// 1. SMARTVISION CONFIGURATION
// =================================================

// External sensor I2C pins
#define SDA_PIN 5
#define SCL_PIN 2

#define TOF_ADDRESS 0x29
#define IMU_ADDRESS 0x6B

// Enter your Wi-Fi credentials
#include "Hotspot.h"

// =================================================
// 2. XIAO ESP32-S3 SENSE CAMERA PINS
// =================================================

#define PWDN_GPIO_NUM    -1
#define RESET_GPIO_NUM   -1
#define XCLK_GPIO_NUM    10

#define SIOD_GPIO_NUM    40
#define SIOC_GPIO_NUM    39

#define Y9_GPIO_NUM      48
#define Y8_GPIO_NUM      11
#define Y7_GPIO_NUM      12
#define Y6_GPIO_NUM      14
#define Y5_GPIO_NUM      16
#define Y4_GPIO_NUM      18
#define Y3_GPIO_NUM      17
#define Y2_GPIO_NUM      15

#define VSYNC_GPIO_NUM   38
#define HREF_GPIO_NUM    47
#define PCLK_GPIO_NUM    13

// =================================================
// 3. SENSOR OBJECTS
// =================================================

Adafruit_VL53L5CX tof;
VL53L5CX_ResultsData tofResults;

LSM6DSO imu;
httpd_handle_t dashboardServer = nullptr;
httpd_handle_t cameraServer = nullptr;

bool cameraReady = false;
bool tofReady = false;
bool imuReady = false;

// Latest sensor readings
int distanceMM[64];
static int rangeStatus[64];
static portMUX_TYPE snapshotLock = portMUX_INITIALIZER_UNLOCKED;
static uint32_t tofSeq=0, imuSeq=0, tofReadMs=0, imuReadMs=0, sessionId=0;
static bool gotTof=false, gotImu=false;


float accelX = 0;
float accelY = 0;
float accelZ = 0;

float gyroX = 0;
float gyroY = 0;
float gyroZ = 0;

unsigned long lastIMURead = 0;
unsigned long lastSerialPrint = 0;

// =================================================
// 4. CAMERA INITIALIZATION
// =================================================

void startCamera() {

  camera_config_t config = {};

  config.ledc_channel = LEDC_CHANNEL_0;
  config.ledc_timer = LEDC_TIMER_0;

  config.pin_d0 = Y2_GPIO_NUM;
  config.pin_d1 = Y3_GPIO_NUM;
  config.pin_d2 = Y4_GPIO_NUM;
  config.pin_d3 = Y5_GPIO_NUM;
  config.pin_d4 = Y6_GPIO_NUM;
  config.pin_d5 = Y7_GPIO_NUM;
  config.pin_d6 = Y8_GPIO_NUM;
  config.pin_d7 = Y9_GPIO_NUM;

  config.pin_xclk = XCLK_GPIO_NUM;
  config.pin_pclk = PCLK_GPIO_NUM;
  config.pin_vsync = VSYNC_GPIO_NUM;
  config.pin_href = HREF_GPIO_NUM;

  config.pin_sccb_sda = SIOD_GPIO_NUM;
  config.pin_sccb_scl = SIOC_GPIO_NUM;

  config.pin_pwdn = PWDN_GPIO_NUM;
  config.pin_reset = RESET_GPIO_NUM;

  config.xclk_freq_hz = 20000000;
  config.pixel_format = PIXFORMAT_JPEG;

  config.frame_size = FRAMESIZE_VGA;
  config.jpeg_quality = 12;

  if (psramFound()) {
    config.fb_count = 2;
    config.fb_location = CAMERA_FB_IN_PSRAM;
    config.grab_mode = CAMERA_GRAB_LATEST;
  } else {
    config.fb_count = 1;
    config.frame_size = FRAMESIZE_QVGA;
    config.fb_location = CAMERA_FB_IN_DRAM;
    config.grab_mode = CAMERA_GRAB_WHEN_EMPTY;
  }

  esp_err_t error = esp_camera_init(&config);

  if (error == ESP_OK) {
    cameraReady = true;
    Serial.println("CAMERA READY");

    sensor_t *s = esp_camera_sensor_get();

    if (s != nullptr) {
      Serial.printf("Camera PID: 0x%04X\n", s->id.PID);
    }

  } else {
    Serial.printf("Camera initialization failed: 0x%x\n", error);
  }
}

// =================================================
// 5. VL53L5CX INITIALIZATION
// =================================================

void startToF() {

  Serial.println("Starting VL53L5CX...");

  if (!tof.begin(TOF_ADDRESS, &Wire, 400000)) {
    Serial.println("VL53L5CX NOT FOUND");
    return;
  }

  if (!tof.setResolution(64)) {
    Serial.println("ToF resolution configuration failed");
    return;
  }

  if (!tof.setRangingFrequency(5)) {
    Serial.println("ToF frequency configuration failed");
    return;
  }

  if (!tof.startRanging()) {
    Serial.println("ToF ranging failed");
    return;
  }

  tofReady = true;
  Serial.println("VL53L5CX READY - 8x8");
}

// =================================================
// 6. LSM6DSO INITIALIZATION
// =================================================

void startIMU() {

  Serial.println("Starting LSM6DSO...");

  if (!imu.begin(IMU_ADDRESS, Wire)) {
    Serial.println("LSM6DSO NOT FOUND");
    return;
  }

  imu.initialize(BASIC_SETTINGS);

  imuReady = true;

  Serial.println("LSM6DSO READY");
}

// =================================================
// 7. READ DISTANCE SENSOR
// =================================================

void readToF() {

  if (!tofReady) return;

  if (tof.isDataReady()) {

    if (tof.getRangingData(&tofResults)) {

      const uint32_t stamp=millis();
      portENTER_CRITICAL(&snapshotLock);
      for (int i=0; i<64; ++i) {
#if defined(VL53L5CX_NB_TARGET_PER_ZONE)
        const int index=i*VL53L5CX_NB_TARGET_PER_ZONE;
#else
        const int index=i;
#endif
        distanceMM[i]=tofResults.distance_mm[index];
#if !defined(VL53L5CX_DISABLE_TARGET_STATUS) && !defined(SV_OMIT_TARGET_STATUS)
        rangeStatus[i]=tofResults.target_status[index];
#else
        rangeStatus[i]=-1;
#endif
      }
      tofReadMs=stamp;
      ++tofSeq;
      gotTof=true;
      portEXIT_CRITICAL(&snapshotLock);
    }
  }
}

// =================================================
// 8. READ ACCELEROMETER AND GYROSCOPE
// =================================================

void readIMU() {

  if (!imuReady) return;

  if (millis() - lastIMURead >= 100) {

    lastIMURead = millis();

    const float ax=imu.readFloatAccelX(), ay=imu.readFloatAccelY(), az=imu.readFloatAccelZ();
    const float gx=imu.readFloatGyroX(), gy=imu.readFloatGyroY(), gz=imu.readFloatGyroZ();
    const uint32_t stamp=millis();
    if (isfinite(ax) && isfinite(ay) && isfinite(az) &&
        isfinite(gx) && isfinite(gy) && isfinite(gz)) {
      portENTER_CRITICAL(&snapshotLock);
      accelX=ax; accelY=ay; accelZ=az;
      gyroX=gx; gyroY=gy; gyroZ=gz;
      imuReadMs=stamp;
      ++imuSeq;
      gotImu=true;
      portEXIT_CRITICAL(&snapshotLock);
    }
  }
}

// =================================================
// 9. SERIAL MONITOR OUTPUT
// =================================================

void printSensorData() {

  if (millis() - lastSerialPrint < 1000) return;

  lastSerialPrint = millis();

  Serial.println("\n========== SMARTVISION ==========");

  Serial.println("\nVL53L5CX DISTANCE MATRIX (mm)");

  if (tofReady) {

    for (int row = 0; row < 8; row++) {

      for (int col = 0; col < 8; col++) {

        int index = row * 8 + col;

        Serial.printf("%5d ", distanceMM[index]);
      }

      Serial.println();
    }

  } else {
    Serial.println("NOT AVAILABLE");
  }

  Serial.println("\nLSM6DSO ACCELERATION");

  Serial.printf("X: %.3f\n", accelX);
  Serial.printf("Y: %.3f\n", accelY);
  Serial.printf("Z: %.3f\n", accelZ);

  Serial.println("\nLSM6DSO GYROSCOPE");

  Serial.printf("X: %.3f\n", gyroX);
  Serial.printf("Y: %.3f\n", gyroY);
  Serial.printf("Z: %.3f\n", gyroZ);

  Serial.println("\nCAMERA STATUS");

  Serial.println(cameraReady ? "READY" : "NOT AVAILABLE");

  Serial.println("=================================");
}

// =================================================
// 10. WEB DASHBOARD
// =================================================

static const char INDEX_HTML[] PROGMEM = R"rawliteral(
<!DOCTYPE html>
<html>
<head>
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>SmartVision</title>
<style>
body {
  background:#111827;
  color:white;
  font-family:Arial;
  text-align:center;
  margin:15px;
}
img {
  width:100%;
  max-width:640px;
  border-radius:12px;
}
.card {
  background:#1f2937;
  padding:14px;
  margin:12px auto;
  border-radius:12px;
  max-width:640px;
}
pre {
  text-align:left;
  white-space:pre-wrap;
  font-size:14px;
}
</style>
</head>
<body>

<h2>SMARTVISION AI GLASSES</h2>

<div class="card">
<h3>Live Camera</h3>
<img id="camera"
style="width:100%;max-width:640px;">
</div>

<div class="card">
<h3>VL53L5CX Distance Matrix</h3>
<pre id="tof">Loading...</pre>
</div>

<div class="card">
<h3>LSM6DSO Movement</h3>
<pre id="imu">Loading...</pre>
</div>

<script>
document.getElementById('camera').src =
  location.protocol + "//" + location.hostname + ":81/stream";
async function updateSensors() {
  try {
    const response = await fetch('/sensors');
    const data = await response.json();

    document.getElementById('tof').textContent =
      data.distance.map((v,i) =>
        (i % 8 === 0 ? '\n' : '') +
        String(v).padStart(5,' ') + ' '
      ).join('');

    document.getElementById('imu').textContent =
      'Accel X: ' + data.ax.toFixed(3) +
      '\nAccel Y: ' + data.ay.toFixed(3) +
      '\nAccel Z: ' + data.az.toFixed(3) +
      '\nGyro X: ' + data.gx.toFixed(3) +
      '\nGyro Y: ' + data.gy.toFixed(3) +
      '\nGyro Z: ' + data.gz.toFixed(3);

  } catch(e) {
    console.log(e);
  }
}

setInterval(updateSensors,500);
updateSensors();
</script>

</body>
</html>
)rawliteral";

static esp_err_t indexHandler(httpd_req_t *req) {

  httpd_resp_set_type(req, "text/html");

  return httpd_resp_send(
    req,
    INDEX_HTML,
    HTTPD_RESP_USE_STRLEN
  );
}

// =================================================
// 11. SENSOR JSON ENDPOINT
// =================================================

static esp_err_t sensorHandler(httpd_req_t *req) {

  int mm[64], status[64];
  float ax,ay,az,gx,gy,gz;
  uint32_t ts,is,tn,in;
  bool tOK,iOK;
  portENTER_CRITICAL(&snapshotLock);
  memcpy(mm,distanceMM,sizeof(mm));
  memcpy(status,rangeStatus,sizeof(status));
  ax=accelX; ay=accelY; az=accelZ;
  gx=gyroX; gy=gyroY; gz=gyroZ;
  ts=tofReadMs; is=imuReadMs; tn=tofSeq; in=imuSeq;
  tOK=gotTof; iOK=gotImu;
  portEXIT_CRITICAL(&snapshotLock);
  const uint32_t now=millis();
  char json[2048];
  size_t used=0;
  auto append=[&](const char *fmt, auto... args)->bool {
    const int written=snprintf(json+used,sizeof(json)-used,fmt,args...);
    if (written<0 || (size_t)written>=sizeof(json)-used) return false;
    used+=(size_t)written;
    return true;
  };
  bool ok=append("{\"distance\":[");
  for (int i=0;ok && i<64;++i) ok=append("%s%d",i?",":"",mm[i]);
  ok=ok && append("],\"target_status\":[");
  for (int i=0;ok && i<64;++i) ok=append("%s%d",i?",":"",tOK?status[i]:-1);
  ok=ok && append("],\"ax\":%.5f,\"ay\":%.5f,\"az\":%.5f,\"gx\":%.5f,\"gy\":%.5f,\"gz\":%.5f,"
     "\"sv_version\":2,\"boot_id\":%lu,\"tof_sequence\":%lu,\"tof_read_ms\":%lu,\"tof_age_ms\":%ld,"
     "\"imu_sequence\":%lu,\"imu_read_ms\":%lu,\"imu_age_ms\":%ld}",
     ax,ay,az,gx,gy,gz,(unsigned long)sessionId,(unsigned long)tn,(unsigned long)ts,
     tOK?(long)(now-ts):-1L,(unsigned long)in,(unsigned long)is,iOK?(long)(now-is):-1L);
  if (!ok) return httpd_resp_send_err(req,HTTPD_500_INTERNAL_SERVER_ERROR,"snapshot overflow");
  httpd_resp_set_type(req,"application/json");
  httpd_resp_set_hdr(req,"Cache-Control","no-store");
  return httpd_resp_send(req,json,used);
}

// =================================================
// 12. CAMERA STREAM HANDLER
// =================================================

static esp_err_t streamHandler(httpd_req_t *req) {

  httpd_resp_set_type(
    req,
    "multipart/x-mixed-replace;boundary=frame"
  );

  bool firstFrame = true;

  while (true) {

    camera_fb_t *fb = esp_camera_fb_get();

    if (!fb) {
      Serial.println("Camera frame failed");
      return ESP_FAIL;
    }

    char header[192];
    const unsigned long dequeuedMs=millis();

    size_t hlen = snprintf(
      header,
      sizeof(header),
      "Content-Type: image/jpeg\r\n"
      "Content-Length: %u\r\nX-SV-Dequeue-Ms: %lu\r\n\r\n",
      (unsigned int)fb->len, dequeuedMs
    );

    const char *boundary = firstFrame
      ? "--frame\r\n"
      : "\r\n--frame\r\n";

    esp_err_t res = httpd_resp_send_chunk(
      req, boundary, strlen(boundary)
    );

    if (res == ESP_OK) {
      res = httpd_resp_send_chunk(req, header, hlen);
    }

    if (res == ESP_OK) {
      res = httpd_resp_send_chunk(
        req, (const char *)fb->buf, fb->len
      );
    }

    esp_camera_fb_return(fb);

    if (res != ESP_OK) {
      break;
    }

    firstFrame = false;
  }

  return ESP_OK;
}
// =================================================
// 13. START WEB SERVER
// =================================================

void startWebServer() {

  // SERVER 1: Dashboard and sensors
  httpd_config_t config = HTTPD_DEFAULT_CONFIG();

  config.server_port = 80;
  config.stack_size = 8192;
  config.ctrl_port = 32768;
  config.max_uri_handlers = 4;

  if (httpd_start(&dashboardServer, &config) == ESP_OK) {

    httpd_uri_t indexURI = {
      .uri = "/",
      .method = HTTP_GET,
      .handler = indexHandler,
      .user_ctx = NULL
    };

    httpd_uri_t sensorURI = {
      .uri = "/sensors",
      .method = HTTP_GET,
      .handler = sensorHandler,
      .user_ctx = NULL
    };

    httpd_register_uri_handler(dashboardServer, &indexURI);
    httpd_register_uri_handler(dashboardServer, &sensorURI);

    Serial.println("DASHBOARD SERVER READY: PORT 80");
  }

  // SERVER 2: Camera
  httpd_config_t streamConfig = HTTPD_DEFAULT_CONFIG();

  streamConfig.server_port = 81;
  streamConfig.ctrl_port = 32769;
  streamConfig.max_uri_handlers = 2;
  streamConfig.stack_size = 8192;

  if (httpd_start(&cameraServer, &streamConfig) == ESP_OK) {

    httpd_uri_t streamURI = {
      .uri = "/stream",
      .method = HTTP_GET,
      .handler = streamHandler,
      .user_ctx = NULL
    };

    httpd_register_uri_handler(cameraServer, &streamURI);

    Serial.println("CAMERA SERVER READY: PORT 81");
  }
}

// =================================================
// 14. WIFI CONNECTION
// =================================================

void startWiFi() {

  WiFi.mode(WIFI_STA);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);

  Serial.print("Connecting to WiFi");

  unsigned long start = millis();

  while (WiFi.status() != WL_CONNECTED &&
         millis() - start < 20000) {

    delay(500);
    Serial.print(".");
  }

  if (WiFi.status() == WL_CONNECTED) {

    Serial.println("\nWiFi connected");

    Serial.print("SmartVision IP: ");
    Serial.println(WiFi.localIP());

    startWebServer();

  } else {
    Serial.println("\nWiFi connection failed");
    Serial.println("Check SSID and password");
  }
}

// =================================================
// 15. SETUP
// =================================================

void setup() {

  Serial.begin(115200);
  sessionId = esp_random();
  delay(2000);

  Serial.println("\n\n");
  Serial.println("SMARTVISION INITIALIZING");

  // External sensor I2C bus
  Wire.begin(SDA_PIN, SCL_PIN);
  Wire.setClock(100000);

  // Initialize sensors
  startToF();
  startIMU();

  // Initialize camera
  startCamera();

  // Connect WiFi
  startWiFi();

  Serial.println("\nSMARTVISION INITIALIZATION COMPLETE");
}

// =================================================
// 16. MAIN LOOP
// =================================================

void loop() {

  readToF();
  readIMU();

  printSensorData();

  delay(5);
}
