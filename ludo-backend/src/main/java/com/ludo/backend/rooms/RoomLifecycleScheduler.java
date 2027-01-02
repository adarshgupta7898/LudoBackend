package com.ludo.backend.rooms;

import com.ludo.backend.realtime.RealtimeSocketHandler;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RoomLifecycleScheduler {
	private final RoomService rooms;
	private final RealtimeSocketHandler realtime;

	public RoomLifecycleScheduler(RoomService rooms, RealtimeSocketHandler realtime) {
		this.rooms = rooms;
		this.realtime = realtime;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void recoverLobbyDeadlinesAfterRestart() {
		rooms.recoverLobbyInactivityDeadlines();
	}

	@Scheduled(fixedDelayString = "${ludo.room.creator-transfer-poll-ms:1000}")
	public void processCreatorDisconnects() {
		for (RoomService.CreatorTransfer transfer : rooms.processDueCreatorTransfers()) {
			if (transfer.creatorAccountId() != null) {
				realtime.broadcastRoomEvent(transfer.roomId(), "ROOM_SNAPSHOT", transfer.creatorAccountId());
			} else {
				realtime.broadcastClosedRoomSnapshot(transfer.roomId(), null, 0);
			}
		}
	}

	@Scheduled(fixedDelayString = "${ludo.room.creator-transfer-poll-ms:1000}")
	public void processExpiredLobbies() {
		for (String roomId : rooms.processExpiredLobbies()) {
			realtime.broadcastClosedRoomSnapshot(roomId, null, 0);
		}
	}
}
