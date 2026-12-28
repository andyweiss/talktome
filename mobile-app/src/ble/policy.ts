// Ported from talktome-apple BluetoothButtonController @ 004d6e76 by Daniel Jocher.
// GATT maps live in catalog.ts. Press/release policy stays here.
// Accessories are strictly momentary: no press pattern ever locks talk.

export {
  BLE_BUTTON_CHARACTERISTIC_UUID,
  BLE_BUTTON_EXPECTED_NAMES,
  BLE_BUTTON_SERVICE_UUID,
  decodeButtonByte,
  matchesExpectedBleName,
} from './catalog';

export type BleTalkAction = 'startTalk' | 'stopTalk' | 'unlockTalk';

export function talkActionForButtonPress(input?: { lockedToTarget?: boolean }): BleTalkAction | null {
  if (input?.lockedToTarget) {
    return null;
  }
  return 'startTalk';
}

export function talkActionForButtonRelease(input: { unlockOnRelease?: boolean }): BleTalkAction {
  return input.unlockOnRelease ? 'unlockTalk' : 'stopTalk';
}
