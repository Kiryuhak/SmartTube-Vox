export const HISTORICAL_QA_DATA = [
  {
    "reportId": "VOX-4D15A94E",
    "appVersion": "32.56-vox.9.1",
    "versionCode": 2446016,
    "platform": "Android TV",
    "device": {
      "model": "BeyondTV",
      "brand": "TCL",
      "sdkInt": 34,
      "release": "14"
    },
    "errorCategory": "PLAYER",
    "severity": "medium",
    "releaseChannel": "stable",
    "status": "NEW",
    "events": [
      {
        "timestamp": 1792080000000,
        "level": "WARN",
        "category": "NETWORK",
        "code": "PLAYER_HTTP_ERROR",
        "message": "Response code: 403",
        "context": {
          "responseCode": "403",
          "sessionId": "sess-old-403"
        }
      },
      {
        "timestamp": 1792085000000,
        "level": "WARN",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка сети при проверке обновлений",
        "context": {
          "reason": "NETWORK_TIMEOUT",
          "sessionId": "sess-old-ota"
        }
      },
      {
        "timestamp": 1792090000000,
        "level": "WARN",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Несоответствие состояния загрузки",
        "context": {
          "downloadId": "dl-old-1",
          "state": "FAILED"
        }
      },
      {
        "timestamp": 1792099950000,
        "level": "ERROR",
        "category": "PLAYER",
        "code": "PLAYER_OUT_OF_MEMORY",
        "message": "Сбой воспроизведения ExoPlayer: OutOfMemoryError",
        "context": {
          "causeClass": "OutOfMemoryError",
          "maxHeapMb": "256",
          "totalHeapMb": "254",
          "freeHeapMb": "2",
          "usedHeapMb": "252",
          "availMemMb": "45",
          "totalMemMb": "1500",
          "lowMemory": "true",
          "selectedResolution": "3840x2160",
          "selectedCodec": "video/avc",
          "activePlayers": "1",
          "recreationCount": "1",
          "playbackSessionId": "sess-live-current-oom"
        }
      }
    ],
    "summary": "Historical QA Diagnostic: VOX-4D15A94E (PLAYER on BeyondTV)",
    "source_kind": "HISTORICAL_QA_EVIDENCE",
    "source_timestamp": "2026-10-15T21:33:20.000Z",
    "evidence_refs": [
      "test/fixtures/vox-diagnostic-VOX-4D15A94E.json"
    ],
    "redacted": true,
    "sync_freshness": "LOCAL_HISTORICAL",
    "is_synthetic": false
  },
  {
    "reportId": "VOX-82E64C77",
    "appVersion": "32.56-vox.8.2-beta.2",
    "versionCode": 2446016,
    "platform": "Android TV",
    "device": {
      "model": "Smart TV Pro",
      "brand": "TCL",
      "sdkInt": 34,
      "release": "14"
    },
    "errorCategory": "PLAYER",
    "severity": "medium",
    "releaseChannel": "beta",
    "status": "NEW",
    "events": [
      {
        "timestamp": 1791948992301,
        "level": "ERROR",
        "category": "PLAYER",
        "code": "PLAYER_HTTP_ERROR",
        "message": "Сбой воспроизведения ExoPlayer",
        "context": {
          "rendererIndex": "-1",
          "sourceType": "HTTP",
          "errorType": "0",
          "causeClass": "InvalidResponseCodeException",
          "isDownloadedItem": "false",
          "responseCode": "403"
        }
      },
      {
        "timestamp": 1791901854409,
        "level": "ERROR",
        "category": "PLAYER",
        "code": "PLAYER_HTTP_ERROR",
        "message": "Сбой воспроизведения ExoPlayer",
        "context": {
          "rendererIndex": "-1",
          "sourceType": "HTTP",
          "errorType": "0",
          "causeClass": "InvalidResponseCodeException",
          "isDownloadedItem": "false",
          "responseCode": "403"
        }
      },
      {
        "timestamp": 1791901847457,
        "level": "ERROR",
        "category": "PLAYER",
        "code": "PLAYER_HTTP_ERROR",
        "message": "Сбой воспроизведения ExoPlayer",
        "context": {
          "rendererIndex": "-1",
          "sourceType": "HTTP",
          "errorType": "0",
          "causeClass": "HttpDataSourceException",
          "isDownloadedItem": "false"
        }
      },
      {
        "timestamp": 1791844662692,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_RATE_LIMIT",
        "message": "Ошибка процесса обновления: Сервер временно ограничил частоту проверок. Попробуйте позже.",
        "context": {
          "errorCode": "RATE_LIMIT",
          "stage": "HTTP",
          "httpStatus": "403",
          "isRetryable": "true",
          "reason": "VoxOtaException",
          "channel": "beta",
          "currentVersion": "32.56-vox.8.2-beta.2"
        }
      },
      {
        "timestamp": 1791838338615,
        "level": "ERROR",
        "category": "PLAYER",
        "code": "PLAYER_HTTP_ERROR",
        "message": "Сбой воспроизведения ExoPlayer",
        "context": {
          "rendererIndex": "-1",
          "sourceType": "HTTP",
          "errorType": "0",
          "causeClass": "InvalidResponseCodeException",
          "isDownloadedItem": "false",
          "responseCode": "403"
        }
      },
      {
        "timestamp": 1791779568464,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791749746214,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791744898737,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791744892177,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791744889934,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791744886756,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791744882053,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791740730278,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_FAILED",
        "message": "Ошибка загрузки перевода",
        "context": {
          "stage": "PREPARING_TRANSLATION",
          "errorCategory": "TRANSLATION_FAILED",
          "reason": "TIMED_OUT_WAITING_FOR_YANDEX_VOT_TRANSLATION_TO_BE",
          "operation": "PREPARING_TRANSLATION",
          "retryCount": "0",
          "videoBytesDownloaded": "0",
          "audioBytesDownloaded": "0",
          "translationBytesDownloaded": "0",
          "freeStorageMb": "41647",
          "outputContainer": "mkv"
        }
      },
      {
        "timestamp": 1791735345221,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791692998355,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791690176461,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791690175697,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-resume-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791690175669,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-trans-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791690175635,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for e7bb3f25-c6d0-457a-b3c1-56ae0be863ee: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791690175596,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for 7c5863a3-a155-422e-a24e-7dbe7d7a97ae: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791690175559,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-ordinary-zoo-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791657556221,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-resume-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791657556192,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-trans-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791657556157,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for e7bb3f25-c6d0-457a-b3c1-56ae0be863ee: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791657556121,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for 7c5863a3-a155-422e-a24e-7dbe7d7a97ae: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791657556075,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-ordinary-zoo-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791657549490,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791652798539,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-resume-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791652798512,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-trans-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791652798481,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for e7bb3f25-c6d0-457a-b3c1-56ae0be863ee: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791652798450,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for 7c5863a3-a155-422e-a24e-7dbe7d7a97ae: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791652798401,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-ordinary-zoo-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791606148337,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-resume-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791606148314,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-trans-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791606148290,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for e7bb3f25-c6d0-457a-b3c1-56ae0be863ee: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791606148268,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for 7c5863a3-a155-422e-a24e-7dbe7d7a97ae: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791606148241,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-ordinary-zoo-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791567762420,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791565344369,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791565338263,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791565335761,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791565326892,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791565319359,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791564690091,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791564355062,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791564336667,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791558692278,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791558687096,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791558684361,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791521507143,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      }
    ],
    "summary": "Historical QA Diagnostic: VOX-82E64C77 (PLAYER on Smart TV Pro)",
    "source_kind": "HISTORICAL_QA_EVIDENCE",
    "source_timestamp": "2026-10-14T19:15:31.535Z",
    "evidence_refs": [
      "test/fixtures/vox-diagnostic-VOX-82E64C77.json"
    ],
    "redacted": true,
    "sync_freshness": "LOCAL_HISTORICAL",
    "is_synthetic": false
  },
  {
    "reportId": "VOX-ACE7107E",
    "appVersion": "32.56-vox.9.1",
    "versionCode": 2446016,
    "platform": "Android TV",
    "device": {
      "model": "Android SDK built for x86_64",
      "brand": "Google",
      "sdkInt": 34,
      "release": "14"
    },
    "errorCategory": "OTA",
    "severity": "low",
    "releaseChannel": "stable",
    "status": "IGNORED",
    "events": [
      {
        "timestamp": 1792099950000,
        "level": "INFO",
        "category": "OTA",
        "code": "OTA_CHECK_STARTED",
        "message": "Автоматическая проверка обновлений в канале AUTO_BETA",
        "context": {
          "channel": "AUTO_BETA"
        }
      }
    ],
    "summary": "Historical QA Diagnostic: VOX-ACE7107E (OTA on Android SDK built for x86_64)",
    "source_kind": "HISTORICAL_QA_EVIDENCE",
    "source_timestamp": "2026-10-15T21:33:20.000Z",
    "evidence_refs": [
      "test/fixtures/vox-diagnostic-VOX-ACE7107E.json"
    ],
    "redacted": true,
    "sync_freshness": "LOCAL_HISTORICAL",
    "is_synthetic": false
  },
  {
    "reportId": "VOX-BAE1F61E",
    "appVersion": "32.56-vox.9",
    "versionCode": 2446016,
    "platform": "Android TV",
    "device": {
      "model": "Smart TV Pro",
      "brand": "TCL",
      "sdkInt": 34,
      "release": "14"
    },
    "errorCategory": "PLAYER",
    "severity": "medium",
    "releaseChannel": "stable",
    "status": "NEW",
    "events": [
      {
        "timestamp": 1791948992301,
        "level": "ERROR",
        "category": "PLAYER",
        "code": "PLAYER_HTTP_ERROR",
        "message": "Сбой воспроизведения ExoPlayer",
        "repeatCount": 3,
        "context": {
          "rendererIndex": "-1",
          "sourceType": "HTTP",
          "errorType": "0",
          "causeClass": "InvalidResponseCodeException",
          "isDownloadedItem": "false",
          "responseCode": "403"
        }
      },
      {
        "timestamp": 1791844662692,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_RATE_LIMIT",
        "message": "Ошибка процесса обновления: Сервер временно ограничил частоту проверок. Попробуйте позже.",
        "context": {
          "errorCode": "RATE_LIMIT",
          "stage": "HTTP",
          "httpStatus": "403",
          "isRetryable": "true",
          "reason": "VoxOtaException",
          "channel": "beta",
          "currentVersion": "32.56-vox.8.2-beta.2"
        }
      },
      {
        "timestamp": 1791838338615,
        "level": "ERROR",
        "category": "PLAYER",
        "code": "PLAYER_HTTP_ERROR",
        "message": "Сбой воспроизведения ExoPlayer",
        "context": {
          "rendererIndex": "-1",
          "sourceType": "HTTP",
          "errorType": "0",
          "causeClass": "InvalidResponseCodeException",
          "isDownloadedItem": "false",
          "responseCode": "403"
        }
      },
      {
        "timestamp": 1791779568464,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "repeatCount": 7,
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791740730278,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_FAILED",
        "message": "Ошибка загрузки перевода",
        "context": {
          "stage": "PREPARING_TRANSLATION",
          "errorCategory": "TRANSLATION_FAILED",
          "reason": "TIMED_OUT_WAITING_FOR_YANDEX_VOT_TRANSLATION_TO_BE",
          "operation": "PREPARING_TRANSLATION",
          "retryCount": "0",
          "videoBytesDownloaded": "0",
          "audioBytesDownloaded": "0",
          "translationBytesDownloaded": "0",
          "freeStorageMb": "41647",
          "outputContainer": "mkv"
        }
      },
      {
        "timestamp": 1791735345221,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "repeatCount": 3,
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791690175635,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for e7bb3f25-c6d0-457a-b3c1-56ae0be863ee: fileValid=true, packagingValid=false, translationValid=true",
        "repeatCount": 4
      },
      {
        "timestamp": 1791657549490,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791652798481,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for e7bb3f25-c6d0-457a-b3c1-56ae0be863ee: fileValid=true, packagingValid=false, translationValid=true",
        "repeatCount": 4
      },
      {
        "timestamp": 1791567762420,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "repeatCount": 13,
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      }
    ],
    "summary": "Historical QA Diagnostic: VOX-BAE1F61E (PLAYER on Smart TV Pro)",
    "source_kind": "HISTORICAL_QA_EVIDENCE",
    "source_timestamp": "2026-10-14T19:43:23.785Z",
    "evidence_refs": [
      "test/fixtures/vox-diagnostic-VOX-BAE1F61E.json"
    ],
    "redacted": true,
    "sync_freshness": "LOCAL_HISTORICAL",
    "is_synthetic": false
  },
  {
    "reportId": "VOX-BDDBE424",
    "appVersion": "32.56-vox.8.2-beta.2",
    "versionCode": 2446016,
    "platform": "Android TV",
    "device": {
      "model": "Smart TV Pro",
      "brand": "TCL",
      "sdkInt": 34,
      "release": "14"
    },
    "errorCategory": "PLAYER",
    "severity": "medium",
    "releaseChannel": "beta",
    "status": "NEW",
    "events": [
      {
        "timestamp": 1791948992301,
        "level": "ERROR",
        "category": "PLAYER",
        "code": "PLAYER_HTTP_ERROR",
        "message": "Сбой воспроизведения ExoPlayer",
        "repeatCount": 3,
        "context": {
          "rendererIndex": "-1",
          "sourceType": "HTTP",
          "errorType": "0",
          "causeClass": "InvalidResponseCodeException",
          "isDownloadedItem": "false",
          "responseCode": "403"
        }
      },
      {
        "timestamp": 1791844662692,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_RATE_LIMIT",
        "message": "Ошибка процесса обновления: Сервер временно ограничил частоту проверок. Попробуйте позже.",
        "context": {
          "errorCode": "RATE_LIMIT",
          "stage": "HTTP",
          "httpStatus": "403",
          "isRetryable": "true",
          "reason": "VoxOtaException",
          "channel": "beta",
          "currentVersion": "32.56-vox.8.2-beta.2"
        }
      },
      {
        "timestamp": 1791838338615,
        "level": "ERROR",
        "category": "PLAYER",
        "code": "PLAYER_HTTP_ERROR",
        "message": "Сбой воспроизведения ExoPlayer",
        "context": {
          "rendererIndex": "-1",
          "sourceType": "HTTP",
          "errorType": "0",
          "causeClass": "InvalidResponseCodeException",
          "isDownloadedItem": "false",
          "responseCode": "403"
        }
      },
      {
        "timestamp": 1791779568464,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "repeatCount": 7,
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791740730278,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_FAILED",
        "message": "Ошибка загрузки перевода",
        "context": {
          "stage": "PREPARING_TRANSLATION",
          "errorCategory": "TRANSLATION_FAILED",
          "reason": "TIMED_OUT_WAITING_FOR_YANDEX_VOT_TRANSLATION_TO_BE",
          "operation": "PREPARING_TRANSLATION",
          "retryCount": "0",
          "videoBytesDownloaded": "0",
          "audioBytesDownloaded": "0",
          "translationBytesDownloaded": "0",
          "freeStorageMb": "41647",
          "outputContainer": "mkv"
        }
      },
      {
        "timestamp": 1791735345221,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "repeatCount": 3,
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791690175697,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-resume-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791690175669,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-trans-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791690175635,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for e7bb3f25-c6d0-457a-b3c1-56ae0be863ee: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791690175596,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for 7c5863a3-a155-422e-a24e-7dbe7d7a97ae: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791690175559,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-ordinary-zoo-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791657556221,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-resume-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791657556192,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-trans-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791657556157,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for e7bb3f25-c6d0-457a-b3c1-56ae0be863ee: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791657556121,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for 7c5863a3-a155-422e-a24e-7dbe7d7a97ae: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791657556075,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-ordinary-zoo-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791657549490,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791652798539,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-resume-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791652798512,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-trans-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791652798481,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for e7bb3f25-c6d0-457a-b3c1-56ae0be863ee: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791652798450,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for 7c5863a3-a155-422e-a24e-7dbe7d7a97ae: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791652798401,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-ordinary-zoo-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791606148337,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-resume-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791606148314,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-trans-rick-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791606148290,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for e7bb3f25-c6d0-457a-b3c1-56ae0be863ee: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791606148268,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for 7c5863a3-a155-422e-a24e-7dbe7d7a97ae: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791606148241,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for p37-ordinary-zoo-20261006: fileValid=true, packagingValid=false, translationValid=true"
      },
      {
        "timestamp": 1791567762420,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "repeatCount": 13,
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      }
    ],
    "summary": "Historical QA Diagnostic: VOX-BDDBE424 (PLAYER on Smart TV Pro)",
    "source_kind": "HISTORICAL_QA_EVIDENCE",
    "source_timestamp": "2026-10-14T03:57:26.438Z",
    "evidence_refs": [
      "test/fixtures/vox-diagnostic-VOX-BDDBE424.json"
    ],
    "redacted": true,
    "sync_freshness": "LOCAL_HISTORICAL",
    "is_synthetic": false
  },
  {
    "reportId": "VOX-D0DF1A08",
    "appVersion": "32.56-vox.9",
    "versionCode": 2446015,
    "platform": "Android TV",
    "device": {
      "model": "Pro Vision 4K",
      "brand": "DuneHD",
      "sdkInt": 30,
      "release": "10"
    },
    "errorCategory": "PLAYER",
    "severity": "medium",
    "releaseChannel": "stable",
    "status": "NEW",
    "events": [
      {
        "timestamp": 1792039950000,
        "level": "WARN",
        "category": "PLAYER",
        "code": "PLAYER_REBUFFER",
        "message": "Буферизация воспроизведения",
        "context": {
          "rootCause": "BUFFER_POLICY_TOO_SMALL",
          "selectedHeight": "2160",
          "bitrate": "10806992",
          "selectedCodec": "av01.0.12M.08",
          "bufferAheadMs": "0",
          "rebufferCount": "1",
          "recommendedMaxQualityHeight": "1080",
          "currentMaxQualityHeight": "0",
          "displayWidth": "1920",
          "displayHeight": "1080"
        }
      }
    ],
    "summary": "Historical QA Diagnostic: VOX-D0DF1A08 (PLAYER on Pro Vision 4K)",
    "source_kind": "HISTORICAL_QA_EVIDENCE",
    "source_timestamp": "2026-10-15T04:53:20.000Z",
    "evidence_refs": [
      "test/fixtures/vox-diagnostic-VOX-D0DF1A08.json"
    ],
    "redacted": true,
    "sync_freshness": "LOCAL_HISTORICAL",
    "is_synthetic": false
  },
  {
    "reportId": "VOX-D134CD89",
    "appVersion": "32.56-vox.9.1",
    "versionCode": 2446016,
    "platform": "Android TV",
    "device": {
      "model": "Smart TV Pro",
      "brand": "TCL",
      "sdkInt": 34,
      "release": "14"
    },
    "errorCategory": "PLAYER",
    "severity": "medium",
    "releaseChannel": "stable",
    "status": "NEW",
    "events": [
      {
        "timestamp": 1791948992301,
        "level": "ERROR",
        "category": "PLAYER",
        "code": "PLAYER_HTTP_ERROR",
        "message": "Сбой воспроизведения ExoPlayer",
        "repeatCount": 3,
        "context": {
          "rendererIndex": "-1",
          "sourceType": "HTTP",
          "errorType": "0",
          "causeClass": "InvalidResponseCodeException",
          "isDownloadedItem": "false",
          "responseCode": "403"
        }
      },
      {
        "timestamp": 1791844662692,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_RATE_LIMIT",
        "message": "Ошибка процесса обновления: Сервер временно ограничил частоту проверок. Попробуйте позже.",
        "isHistorical": true,
        "context": {
          "errorCode": "RATE_LIMIT",
          "stage": "HTTP",
          "httpStatus": "403",
          "isRetryable": "true",
          "reason": "VoxOtaException",
          "channel": "beta",
          "currentVersion": "32.56-vox.8.2-beta.2"
        }
      },
      {
        "timestamp": 1791838338615,
        "level": "ERROR",
        "category": "PLAYER",
        "code": "PLAYER_HTTP_ERROR",
        "message": "Сбой воспроизведения ExoPlayer",
        "context": {
          "rendererIndex": "-1",
          "sourceType": "HTTP",
          "errorType": "0",
          "causeClass": "InvalidResponseCodeException",
          "isDownloadedItem": "false",
          "responseCode": "403"
        }
      },
      {
        "timestamp": 1791779568464,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "repeatCount": 7,
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791740730278,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_FAILED",
        "message": "Ошибка загрузки перевода",
        "context": {
          "stage": "PREPARING_TRANSLATION",
          "errorCategory": "TRANSLATION_FAILED",
          "reason": "TIMED_OUT_WAITING_FOR_YANDEX_VOT_TRANSLATION_TO_BE",
          "operation": "PREPARING_TRANSLATION",
          "retryCount": "0",
          "videoBytesDownloaded": "0",
          "audioBytesDownloaded": "0",
          "translationBytesDownloaded": "0",
          "freeStorageMb": "41647",
          "outputContainer": "mkv"
        }
      },
      {
        "timestamp": 1791735345221,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "repeatCount": 3,
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791690175635,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for e7bb3f25-c6d0-457a-b3c1-56ae0be863ee: fileValid=true, packagingValid=false, translationValid=true",
        "repeatCount": 4
      },
      {
        "timestamp": 1791657549490,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка HTTP-сервера обновлений",
        "context": {
          "errorCode": "HTTP_ERROR",
          "reason": "VoxOtaException"
        }
      },
      {
        "timestamp": 1791652798481,
        "level": "ERROR",
        "category": "DOWNLOAD",
        "code": "DOWNLOAD_STATE_INCONSISTENT",
        "message": "Download completed state invariant violated for e7bb3f25-c6d0-457a-b3c1-56ae0be863ee: fileValid=true, packagingValid=false, translationValid=true",
        "repeatCount": 4
      },
      {
        "timestamp": 1791567762420,
        "level": "ERROR",
        "category": "OTA",
        "code": "OTA_FAILED",
        "message": "Ошибка процесса обновления: Ошибка сети при проверке обновления",
        "repeatCount": 13,
        "context": {
          "errorCode": "NETWORK_ERROR",
          "reason": "VoxOtaException"
        }
      }
    ],
    "summary": "Historical QA Diagnostic: VOX-D134CD89 (PLAYER on Smart TV Pro)",
    "source_kind": "HISTORICAL_QA_EVIDENCE",
    "source_timestamp": "2026-10-15T04:14:43.966Z",
    "evidence_refs": [
      "test/fixtures/vox-diagnostic-VOX-D134CD89.json"
    ],
    "redacted": true,
    "sync_freshness": "LOCAL_HISTORICAL",
    "is_synthetic": false
  }
];
