/**
 *  Unifi Access Lock driver for Hubitat
 *
 *  Copyright © 2023 Garth Braithwaite
 *
 *  Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except
 *  in compliance with the License. You may obtain a copy of the License at:
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software distributed under the License is distributed
 *  on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License
 *  for the specific language governing permissions and limitations under the License.
 *
 * Hubitat is the Trademark and Intellectual Property of Hubitat, Inc.
 * Unifi is the Trademark and Intellectual Property of Ubiquiti Networks, Inc.
 */

metadata {
  definition(
    name: "Unifi Access Lock",
    namespace: "unifi-access",
    author: "Garth Braithwaite",
    importUrl: "https://raw.githubusercontent.com/garthdb/hubitat-unifi-access-lock/main/drivers/Unifi-Access-Lock.groovy"
  ) {
    capability "Lock"
    capability "Polling"
    capability "Refresh"
  }

  preferences {
    input name: "host",
      type: "string",
      title: "The API host address of the Unifi Access Controller (e.g. https://console-ip:12445)",
      required: true,
      defaultValue: ""
    input name: "token",
      type: "string",
      title: "The API token for the Unifi Access Controller",
      required: true,
      defaultValue: ""
    input name: "doorId",
      type: "string",
      title: "The ID of the door to control",
      required: true,
      defaultValue: ""
    input name: "pollInterval",
      type: "enum",
      title: "How often to check the door status automatically",
      options: ["0": "Never", "5": "Every 5 seconds", "10": "Every 10 seconds", "30": "Every 30 seconds", "60": "Every minute"],
      required: true,
      defaultValue: "0"
  }
}


def updated() {
  unschedule()
  String interval = pollInterval ?: "0"
  if (interval == "60") {
    runEvery1Minute("poll")
  } else if (interval != "0") {
    schedule("0/${interval} * * * * ?", "poll")
  }
  refresh()
}


// After a command, check the door every 2 seconds until it reports locked
// or the checks run out.
def followUp() {
  refresh()
  int left = (state.followUpChecks ?: 0) - 1
  state.followUpChecks = left
  if (device.currentValue("lock", true) != "locked") {
    if (left > 0) {
      runIn(2, "followUp")
    } else {
      log.warn "Door ${state.name} has not reported locked since the last command"
    }
  }
}


private void startFollowUp(int firstDelay, int checks) {
  state.followUpChecks = checks
  runIn(firstDelay, "followUp")
}


def lock() {
  // lock_now ends any active unlock schedule and temporary unlock.
  // Requires Unifi Access 1.24.6+ and an API token with the edit:space scope.
  def params = [
    uri: "${host}/api/v1/developer/doors/${doorId}/lock_rule",
    ignoreSSLIssues: true,
    headers: [
      "Authorization": "Bearer ${token}",
      "accept": "application/json"
    ],
    requestContentType: "application/json",
    contentType: "application/json",
    body: [type: "lock_now"]
  ]
  try {
    httpPut(params) { resp ->
      if (resp.data?.code == "SUCCESS") {
        // Report "locked" only once the door relay confirms it.
        startFollowUp(2, 15)
      } else {
        log.error "Error locking door: ${resp.data?.msg}"
      }
    }
  } catch (e) {
    log.error "Error locking door: $e"
  }
}


def unlock() {
  def params = [
    uri: "${host}/api/v1/developer/doors/${doorId}/unlock",
    ignoreSSLIssues: true,
    headers: [
      "Authorization": "Bearer ${token}",
      "accept": "application/json",
      "content-type": "application/json"
    ]
  ]
  try {
    httpPut(params) {
      resp ->
        options = resp.data
      if (options.code == "SUCCESS") {
        sendEvent(name: "lock", value: "unlocked", descriptionText: "Door ${state.name} is unlocked", isStateChange: true)
        // Pick up the automatic relock. Wait first so the relay has time to report the unlock.
        startFollowUp(5, 30)
      } else {
        log.error "Error retrieving door info: ${options.msg}"
      }
    }
  } catch (e) {
    log.error "Error updating door options: $e"
  }
}


def poll() {
  refresh()
}


def refresh() {
  def params = [
    uri: "${host}/api/v1/developer/doors/${doorId}",
    ignoreSSLIssues: true,
    timeout: 5,
    headers: [
      "Authorization": "Bearer ${token}",
      "accept": "application/json",
      "content-type": "application/json"
    ]
  ]
  try {
    httpGet(params) {
      resp ->
        options = resp.data
      if (options.code != "SUCCESS") {
        log.error "Error retrieving door info: ${options.msg}"
      } else {
        state.doorPositionStatus = options.data.door_position_status
        state.floorId = options.data.floor_id
        state.fullName = options.data.full_name
        state.name = options.data.name
        state.type = options.data.type
        if (device.currentValue("lock") != toLockStatus(options.data.door_lock_relay_status)) {
          state.lock = toLockStatus(options.data.door_lock_relay_status)
          sendEvent(name: "lock", value: state.lock, descriptionText: "Door ${state.name} is ${state.lock}", isStateChange: true)
        }
      }
    }
  } catch (e) {
    log.error "Error retrieving door info: $e"
  }
}


private static toLockStatus(door_lock_relay_status) {
  switch (door_lock_relay_status) {
    case "lock":
      return "locked"
    case "unlock":
      return "unlocked"
    default:
      return "unknown"
  }
}
