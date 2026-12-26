package com.metrolist.innertubex.models.body

import com.metrolist.innertubex.models.PlaylistPrivacy
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class EditPlaylistBodyTest {
    @Test
    fun setPlaylistDescriptionActionUsesExpectedMutationPayload() {
        val action = Action.setPlaylistDescriptionAction("A description")

        assertEquals("ACTION_SET_PLAYLIST_DESCRIPTION", action["action"]?.jsonPrimitive?.content)
        assertEquals("A description", action["playlistDescription"]?.jsonPrimitive?.content)
    }

    @Test
    fun playlistAndThumbnailActionsUseExpectedMutationPayloads() {
        val addPlaylist = Action.addPlaylistAction("PL123")
        val setThumbnail = Action.setCustomThumbnailAction("blob-id")
        val removeThumbnail = Action.removeCustomThumbnailAction()

        assertEquals("ACTION_ADD_PLAYLIST", addPlaylist["action"]?.jsonPrimitive?.content)
        assertEquals("PL123", addPlaylist["addedFullListId"]?.jsonPrimitive?.content)
        assertEquals("ACTION_SET_CUSTOM_THUMBNAIL", setThumbnail["action"]?.jsonPrimitive?.content)
        assertEquals(
            "blob-id",
            setThumbnail["addedCustomThumbnail"]
                ?.jsonObject
                ?.get("playlistScottyEncryptedBlobId")
                ?.jsonPrimitive
                ?.content,
        )
        assertEquals("ACTION_REMOVE_CUSTOM_THUMBNAIL", removeThumbnail["action"]?.jsonPrimitive?.content)
    }

    @Test
    fun collaborationActionsUseExpectedMutationPayloads() {
        val privacy = Action.setPlaylistPrivacyAction(PlaylistPrivacy.UNLISTED)
        val stop = Action.stopCollaborationAction()
        val join = Action.joinCollaborationAction("invite-token")

        assertEquals("ACTION_SET_PLAYLIST_PRIVACY", privacy["action"]?.jsonPrimitive?.content)
        assertEquals("UNLISTED", privacy["playlistPrivacy"]?.jsonPrimitive?.content)
        assertEquals(
            "ACTION_CREATE_COLLABORATION_INVITE_LINK",
            Action.createCollaborationInviteAction()["action"]?.jsonPrimitive?.content,
        )
        assertEquals("ACTION_SET_CLOSED_TO_CONTRIBUTIONS", stop["action"]?.jsonPrimitive?.content)
        assertEquals("true", stop["closedToContributions"]?.jsonPrimitive?.content)
        assertEquals("ACTION_JOIN_COLLABORATION", join["action"]?.jsonPrimitive?.content)
        assertEquals("invite-token", join["joinCollaborationToken"]?.jsonPrimitive?.content)
    }
}
