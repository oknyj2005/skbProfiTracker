package com.skbprofitracker.events.models;
import java.util.List;
public class ClientTickEvent {
 private final List<String> lines;
 public ClientTickEvent(List<String> lines){this.lines=lines;}
 public List<String> getScoreboardLines(){return lines;}
}
