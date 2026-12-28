import {
  talkActionForButtonPress,
  talkActionForButtonRelease,
  type BleTalkAction,
} from './policy';

export type BleButtonHandleOptions = {
  lockedToTarget?: boolean;
};

export class BleButtonPolicy {
  private lastPressed: boolean | null = null;
  private unlockOnRelease = false;

  handle(
    pressed: boolean,
    options: BleButtonHandleOptions = {},
  ): BleTalkAction | null {
    if (this.lastPressed === pressed) {
      return null;
    }
    if (!pressed && this.lastPressed !== true) {
      this.lastPressed = false;
      return null;
    }
    this.lastPressed = pressed;
    if (pressed) {
      this.unlockOnRelease = Boolean(options.lockedToTarget);
      return talkActionForButtonPress({ lockedToTarget: options.lockedToTarget });
    }
    const unlockOnRelease = this.unlockOnRelease;
    this.unlockOnRelease = false;
    return talkActionForButtonRelease({ unlockOnRelease });
  }

  isHeld(): boolean {
    return this.lastPressed === true;
  }

  reset(): void {
    this.lastPressed = null;
    this.unlockOnRelease = false;
  }
}
