package com.finmates.social.profile;

/**
 * Who can find a person in Finmates search: everyone, signed-in members, mates (people they follow back) or nobody.
 * NOBODY still lets people open the profile from a link, a post or a mention.
 */
public enum SearchVisibility {
    EVERYONE,
    MEMBERS,
    MATES,
    NOBODY
}
