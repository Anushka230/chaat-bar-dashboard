package com.chaatbar.dashboard;

/** One entry in the import history shown on the Uploads page. */
public record ImportEvent(String at, String kind, String name, String status, String message) {}
