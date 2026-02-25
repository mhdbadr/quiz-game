package de.thm.mni.ip.user.api.dto;

public record CreateUser(
  String username,
  String password,
  String rfidTag
) {
}
