package com.streamvault.tv.models;

import java.io.Serializable;

public class CastMember implements Serializable {
    private int personId;
    private String name;
    private String character;
    private String profileUrl;

    public CastMember(String name, String character, String profileUrl) {
        this(0, name, character, profileUrl);
    }

    public CastMember(int personId, String name, String character, String profileUrl) {
        this.personId = personId;
        this.name = name;
        this.character = character;
        this.profileUrl = profileUrl;
    }

    public int getPersonId() { return personId; }
    public void setPersonId(int personId) { this.personId = personId; }
    public String getName() { return name != null ? name : ""; }
    public String getCharacter() { return character != null ? character : ""; }
    public String getProfileUrl() { return profileUrl; }
    public void setProfileUrl(String profileUrl) { this.profileUrl = profileUrl; }
}
