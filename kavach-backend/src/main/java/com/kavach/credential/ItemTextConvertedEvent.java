package com.kavach.credential;

/**
 * Published by ItemTextConversion at unlock, after the held plain item text was converted and
 * the file scrub attempted. BackupService listens to run a startup backup it postponed. It
 * carries nothing: the listener needs only the fact, and no item text may travel in events.
 */
public record ItemTextConvertedEvent() {
}
