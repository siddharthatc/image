package com.oirviewer.core;

public class OirException extends Exception {
    public OirException(String msg)             { super(msg); }
    public OirException(String msg, Throwable t){ super(msg, t); }
}
