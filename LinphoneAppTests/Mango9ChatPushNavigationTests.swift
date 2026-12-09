import XCTest
import SwiftUI
@testable import LinphoneApp

final class Mango9ChatPushNavigationTests: XCTestCase {
	private let identity = "sip:700@tenant.example.com"

	func testSubaccountRoleLabelsPreserveAccountIdentity() {
		for rawRole in ["buyer", "lead_buyer", "buyer_agent"] {
			let user = Mango9ChatUser(id: 42, name: "Example", avatar: "", category: "agent", role: rawRole)
			XCTAssertEqual(user.roleLabel, "Sub-account")
			XCTAssertEqual(user.role, rawRole)
			XCTAssertEqual(user.category, "agent")
			XCTAssertEqual(user.id, 42)
			XCTAssertEqual(Mango9ChatUser(id: 43, name: "Example", avatar: "", category: rawRole).roleLabel, "Sub-account")
		}
		XCTAssertEqual(Mango9ChatUser(id: 44, name: "Example", avatar: "", category: "client").roleLabel, "Client")
	}

	func testGroupRenameMatchesServerNameValidation() throws {
		XCTAssertEqual(try Mango9ChatGroupDetails.validatedName("  Customer service  "), "Customer service")
		XCTAssertEqual(try Mango9ChatGroupDetails.validatedName(String(repeating: "🎉", count: 120)).unicodeScalars.count, 120)
		for invalid in ["", "  ", "A\n", "A\nB", "A\u{202e}B", "A\u{2066}B", String(repeating: "🎉", count: 121)] {
			XCTAssertThrowsError(try Mango9ChatGroupDetails.validatedName(invalid))
		}
		let details = try JSONDecoder().decode(Mango9ChatGroupDetails.self,
			from: Data(#"{"id":91,"name":"Service","canRename":false,"members":[]}"#.utf8))
		XCTAssertEqual(details.id, 91); XCTAssertFalse(details.canRename)
	}

	@MainActor func testThreePersonLegacyRoomIsAGroupAndNamedTwoPersonGroupStaysAGroup() throws {
		let legacy = try XCTUnwrap(Mango9ChatStore.room(from: ["id": 91, "roomType": 0, "users": [42, 43]]))
		XCTAssertFalse(legacy.isDirect)
		let named = try XCTUnwrap(Mango9ChatStore.room(from: ["id": 92, "roomType": 1, "users": [42], "groupName": "Service"]))
		XCTAssertFalse(named.isDirect); XCTAssertEqual(named.groupName, "Service")
		XCTAssertTrue(try XCTUnwrap(Mango9ChatStore.room(from: ["id": 93, "roomType": 0, "users": [42]])).isDirect)
	}

	@MainActor func testGroupUsesServerNameInsteadOfParticipantList() {
		var group = room("91", direct: false)
		group.groupName = "Customer service"
		XCTAssertEqual(Mango9ChatStore.shared.groupTitle(group), "Customer service")
	}

	func testNotificationMuteCacheIsScopedToExactAccountAndRoom() {
		let suite = "mango9-notification-test-" + UUID().uuidString
		let defaults = UserDefaults(suiteName: suite)!
		defer { defaults.removePersistentDomain(forName: suite) }
		Mango9ChatNotificationSettings.cache(true, roomID: "91", identity: identity, crmID: "test", defaults: defaults)
		XCTAssertTrue(Mango9ChatNotificationSettings.isMuted(roomID: "91", identity: identity, crmID: "test", defaults: defaults))
		XCTAssertFalse(Mango9ChatNotificationSettings.isMuted(roomID: "92", identity: identity, crmID: "test", defaults: defaults))
		XCTAssertFalse(Mango9ChatNotificationSettings.isMuted(roomID: "91", identity: identity, crmID: "another", defaults: defaults))
		XCTAssertFalse(Mango9ChatNotificationSettings.isMuted(roomID: "91", identity: "sip:100@tenant.example.com", crmID: "test", defaults: defaults))
		XCTAssertFalse(Mango9ChatNotificationSettings.isMuted(roomID: "91", identity: nil, crmID: "test", defaults: defaults))
		Mango9ChatNotificationSettings.cache(false, roomID: "91", identity: identity, crmID: "test", defaults: defaults)
		XCTAssertFalse(Mango9ChatNotificationSettings.isMuted(roomID: "91", identity: identity, crmID: "test", defaults: defaults))
	}

	func testNotificationPreferenceRequiresSuccessfulResponseForExactRoom() throws {
		let url = URL(string: "https://chat.example.invalid/push/rooms/91")!
		let success = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!
		let unavailable = HTTPURLResponse(url: url, statusCode: 404, httpVersion: nil, headerFields: nil)!
		let data = Data(#"{"room_id":"91","muted":true}"#.utf8)
		XCTAssertTrue(try Mango9ChatNotificationSettings.decode(data, response: success, roomID: "91"))
		XCTAssertThrowsError(try Mango9ChatNotificationSettings.decode(data, response: success, roomID: "92"))
		XCTAssertThrowsError(try Mango9ChatNotificationSettings.decode(data, response: unavailable, roomID: "91"))
		XCTAssertThrowsError(try Mango9ChatNotificationSettings.decode(Data(), response: success, roomID: "91"))
	}

	private func room(
		_ id: String,
		direct: Bool = true,
		userIds: [Int] = [42],
		latest: String = ""
	) -> Mango9ChatRoom {
		Mango9ChatRoom(
			id: id,
			userIds: userIds,
			latest: latest,
			lastMessage: "Test message",
			unread: 1,
			isDirect: direct
		)
	}

	func testRoomsSortNewestFirstAfterLiveUpdates() {
		let older = room("12", latest: "2026-09-06T12:00:00.000Z")
		let newest = room("91", latest: "2026-09-06T12:01:00.000Z")
		XCTAssertEqual(
			Mango9TeamChatOrdering.roomsByRecency([older, newest]).map(\.id),
			["91", "12"]
		)
	}

	func testPeopleWithConversationsSortByRecencyBeforeDirectoryOnlyUsers() {
		let alphabeticalOnly = Mango9ChatUser(id: 1, name: "Aaron", avatar: "", category: "")
		let older = Mango9ChatUser(id: 2, name: "Beth", avatar: "", category: "")
		let newest = Mango9ChatUser(id: 3, name: "Zoe", avatar: "", category: "")
		let ordered = Mango9TeamChatOrdering.usersByRecency(
			[alphabeticalOnly, older, newest],
			roomPreviews: [
				older.id: room("12", userIds: [older.id], latest: "2026-09-06T12:00:00.000Z"),
				newest.id: room("91", userIds: [newest.id], latest: "2026-09-06T12:01:00.000Z"),
			]
		)
		XCTAssertEqual(ordered.map(\.id), [newest.id, older.id, alphabeticalOnly.id])
	}

	func testPushAlwaysResolvesExactRoomNotSenderConversation() throws {
		let target = Mango9ChatTarget(userId: 42, name: "Teammate", roomId: "91")
		let notifiedRoom = room("91", direct: false)
		XCTAssertEqual(try target.resolve(rooms: [room("12"), notifiedRoom], users: []), .room(notifiedRoom))
	}

	func testColdDirectoryDoesNotFallBackToCreatingSenderChat() {
		let target = Mango9ChatTarget(userId: 42, name: "Teammate", roomId: "91")
		XCTAssertThrowsError(try target.resolve(rooms: [], users: []))
		XCTAssertThrowsError(try target.resolve(rooms: [room("12")], users: []))
	}

	func testDirectoryArrivalResolvesSamePushAfterRetry() throws {
		let target = Mango9ChatTarget(userId: 42, name: "Teammate", roomId: "91")
		XCTAssertThrowsError(try target.resolve(rooms: [], users: []))
		XCTAssertEqual(try target.resolve(rooms: [room("91")], users: []), .room(room("91")))
	}

	func testRoomOnlyPushAndExistingContactNavigationRemainSupported() throws {
		XCTAssertEqual(
			try Mango9ChatTarget(userId: 0, name: "Group", roomId: "91").resolve(rooms: [room("91")], users: []),
			.room(room("91"))
		)
		XCTAssertEqual(
			try Mango9ChatTarget(userId: 42, name: "Teammate").resolve(rooms: [], users: []),
			.user(Mango9ChatUser(id: 42, name: "Teammate", avatar: "", category: ""))
		)
	}

	func testOutgoingScreenCannotCloseReplacementEvenForSameRoom() {
		var state = Mango9ChatOpenState()
		let outgoingOwner = UUID()
		let old = state.begin(owner: outgoingOwner, identity: identity)
		let current = state.begin(owner: UUID(), identity: identity)
		XCTAssertFalse(state.cancel(owner: outgoingOwner))
		XCTAssertFalse(state.isCurrent(old, identity: identity))
		XCTAssertTrue(state.isCurrent(current, identity: identity))
	}

	func testRetryRejectsLateResultFromEarlierAttempt() {
		var state = Mango9ChatOpenState()
		let owner = UUID()
		let timedOut = state.begin(owner: owner, identity: identity)
		let retry = state.begin(owner: owner, identity: identity)
		XCTAssertFalse(state.isCurrent(timedOut, identity: identity))
		XCTAssertTrue(state.isCurrent(retry, identity: identity))
		XCTAssertTrue(state.cancel(owner: owner))
		XCTAssertFalse(state.isCurrent(retry, identity: identity))
	}

	func testAccountSwitchRejectsPendingHistory() {
		var state = Mango9ChatOpenState()
		let request = state.begin(owner: UUID(), identity: identity)
		XCTAssertFalse(state.isCurrent(request, identity: "sip:700@other.example.com"))
		XCTAssertFalse(state.isCurrent(request, identity: nil))
		XCTAssertTrue(state.isCurrent(request, identity: identity))
	}

	@MainActor
	func testChatPushAcceptsStringAndNumericRoomIDsWithoutChangingOtherPushTypes() {
		let delegate = AppDelegate()
		for roomID: Any in ["91", 91] {
			let target = delegate.mango9ChatTarget(from: ["mango9": [
				"event": "chat.message", "sender_user_id": 42, "room_id": roomID, "name": "Teammate"
			]])
			XCTAssertEqual(target, Mango9ChatTarget(userId: 42, name: "Teammate", roomId: "91"))
		}
		XCTAssertNil(delegate.mango9ChatTarget(from: ["mango9": ["event": "sms.message", "room_id": "91"]]))
		XCTAssertNil(delegate.mango9ChatTarget(from: ["CallId": "call-only"]))
		XCTAssertNil(delegate.mango9ChatTarget(from: ["mango9": ["event": "chat.message"]]))
	}
}

// Exercise the real conversation builder, not just SMS transport helpers. The
// device crash was in generic View metadata construction before messages rendered.
final class Mango9ConversationRenderingTests: XCTestCase {
	@MainActor
	func testSMSConversationRepeatedPresentationAndLiveMessageUpdates() async throws {
#if targetEnvironment(simulator)
		let shared = SharedMainViewModel.shared
		let previousSMS = shared.displayedSMS
		let previousConversation = shared.displayedConversation
		let previousDraft = shared.pendingSMSComposerText
		shared.displayedSMS = Mango9SMSTarget(phone: "15555550123", name: "SMS render test")
		shared.displayedConversation = nil
		defer {
			shared.displayedSMS = previousSMS
			shared.displayedConversation = previousConversation
			shared.pendingSMSComposerText = previousDraft
		}
		let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
		let window = UIWindow(windowScene: scene)
		window.frame = CGRect(x: 0, y: 0, width: 393, height: 852)
		defer { window.isHidden = true; window.rootViewController = nil }
		let listModel = ConversationsListViewModel()
		let profile = AccountProfileViewModel()
		let navigation = NavigationManager()
		for iteration in 0..<8 {
			let model = ConversationViewModel(startAutomatically: false)
			XCTAssertTrue(model.isSMSConversation)
			// Drain the initial Combine subscriptions before injecting offline rows.
			try await Task.sleep(nanoseconds: 30_000_000)
			let view = screen(model: model)
				.environmentObject(listModel)
				.environmentObject(profile)
				.environmentObject(navigation)
			window.rootViewController = UIHostingController(rootView: view)
			window.makeKeyAndVisible()
			try await Task.sleep(nanoseconds: 50_000_000)
			window.layoutIfNeeded()
			var rows: [EventLogMessage] = []
			for index in 0..<12 {
				let message = Message(id: "render-\(iteration)-\(index)", status: index.isMultiple(of: 3) ? .sent : .received,
					createdAt: Date(timeIntervalSince1970: 1_789_000_000 + Double(index)),
					isOutgoing: index.isMultiple(of: 2), isEditable: false, isRetractable: true,
					isEdited: false, isRetracted: false, dateReceived: 1_789_000_000,
					address: "15555550123", isFirstMessage: true, text: "Offline SMS render fixture \(index)")
				rows.insert(EventLogMessage(eventModel: EventModel(carrierMessageId: message.id), message: message), at: 0)
				model.conversationMessagesSection = [MessagesSection(date: .init(timeIntervalSince1970: 1_789_000_000), chatRoomID: "sms:15555550123", rows: rows)]
				model.displayedConversationHistorySize = rows.count
				try await Task.sleep(nanoseconds: 30_000_000)
				window.layoutIfNeeded()
			}
			// Let the existing UITableView insertion animations settle before capture.
			try await Task.sleep(nanoseconds: 400_000_000)
			let table = try XCTUnwrap(firstTable(in: window))
			XCTAssertEqual(table.numberOfRows(inSection: 0), rows.count)
			if iteration == 0 { capture(window, name: "SMS incoming and outgoing messages") }
			var selected = try XCTUnwrap(iteration.isMultiple(of: 2) ? rows.first : rows.first(where: { $0.message.isOutgoing }))
			if selected.message.isOutgoing { selected.message.status = .error }
			model.selectedMessage = selected
			try await Task.sleep(nanoseconds: 60_000_000)
			window.layoutIfNeeded()
			if iteration == 0 { capture(window, name: "SMS long press actions") }
			if iteration == 1 { capture(window, name: "SMS failed outgoing message actions") }
			model.selectedMessage = nil
			model.messageToReply = rows.last
			model.mediasToSend = [Attachment(id: "document-fixture", name: "Example.pdf", url: URL(fileURLWithPath: "/nonexistent/example.pdf"), type: .pdf)]
			try await Task.sleep(nanoseconds: 60_000_000)
			window.layoutIfNeeded()
			if iteration == 0 { capture(window, name: "SMS reply and attachment composer") }
			model.messageToReply = nil
			model.mediasToSend = []
			window.rootViewController = nil
		}
#else
		throw XCTSkip("Offline fixture test is simulator-only; never alter a real phone's account state.")
#endif
	}

	@MainActor
	private func firstTable(in view: UIView) -> UITableView? {
		if let table = view as? UITableView { return table }
		for child in view.subviews {
			if let table = firstTable(in: child) { return table }
		}
		return nil
	}

	@MainActor
	private func screen(model: ConversationViewModel) -> ConversationFragment {
		ConversationFragment(conversationViewModel: model,
			isShowConversationFragment: .constant(true), isShowStartCallGroupPopup: .constant(false),
			isShowDeleteMessagePopup: .constant(false), isShowEditContactFragment: .constant(false),
			isShowEditContactFragmentAddress: .constant(""), isShowScheduleMeetingFragment: .constant(false),
			isShowScheduleMeetingFragmentSubject: .constant(""), isShowScheduleMeetingFragmentParticipants: .constant([]),
			isShowConversationInfoPopup: .constant(false), conversationInfoPopupText: .constant(""),
			isShowRemoveParticipantPopup: .constant(false), showLeaveConversationPopup: .constant(false),
			showDeleteConversationPopup: .constant(false), showDeleteConversationHistoryPopup: .constant(false))
	}

	@MainActor
	private func capture(_ window: UIWindow, name: String) {
		let image = UIGraphicsImageRenderer(size: window.bounds.size).image { _ in
			XCTAssertTrue(window.drawHierarchy(in: window.bounds, afterScreenUpdates: true))
		}
		let attachment = XCTAttachment(image: image)
		attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
	}
}

final class Mango9MessageNotificationRoutingTests: XCTestCase {
	private let identity = "sip:7@tenant.example.invalid"
	private let conversation = "00000000-0000-4000-8000-000000000042"
	private func payload(_ event: String) -> [String: Any] {
		["event": event, "crm_id": "tenant", "sip_identity": identity,
			"conversation_id": conversation, "thread_id": conversation,
			"room_id": "91", "sender_user_id": 42, "phone": "+1 555 555 0123", "name": "Fixture"]
	}
	@MainActor func testEachInboundChannelSelectsItsExactDestinationForNestedAndFlatPayloads() throws {
		let delegate = AppDelegate()
		for (event, tab) in [("sms.received", Mango9ConversationTab.sms), ("chat.message", .team), ("social.message", .social), ("livechat.message", .live)] {
			for nested in [false, true] {
				let raw: [AnyHashable: Any] = nested ? ["mango9": payload(event)] : Dictionary(uniqueKeysWithValues: payload(event).map { (AnyHashable($0.key), $0.value) })
				let route = try XCTUnwrap(Mango9MessagePushRoute(userInfo: raw, delegate: delegate))
				XCTAssertEqual(route.tab, tab); XCTAssertEqual(route.identity, identity); XCTAssertEqual(route.crmID, "tenant")
				switch route.destination {
				case .live(let value): XCTAssertEqual(value.id, conversation)
				case .social(let value): XCTAssertEqual(value.id, conversation)
				case .team(let value): XCTAssertEqual(value.roomId, "91")
				case .sms(let value): XCTAssertEqual(value.phone, "15555550123")
				}
			}
		}
	}
	@MainActor func testPayloadAliasesAndNestedScopeRemainConsistent() throws {
		let delegate = AppDelegate()
		let route = try XCTUnwrap(Mango9MessagePushRoute(userInfo: [
			"mango9_event": "livechat.message", "crmId": "tenant", "sipIdentity": identity,
			"conversation_id": conversation
		], delegate: delegate))
		XCTAssertEqual(route.tab, .live)
		let nested = try XCTUnwrap(Mango9MessagePushRoute(userInfo: [
			"event": "sms.received", "crm_id": "different", "sip_identity": "sip:8@tenant.example.invalid",
			"mango9": payload("livechat.message")
		], delegate: delegate))
		XCTAssertEqual(nested.tab, .live); XCTAssertEqual(nested.crmID, "tenant"); XCTAssertEqual(nested.identity, identity)
	}
	@MainActor func testUnknownMalformedOrUnscopedMessagesNeverFallBackToSMS() {
		let delegate = AppDelegate()
		for event in ["", "livechat.unknown", "incoming_call", "social.received"] {
			XCTAssertNil(Mango9MessagePushRoute(userInfo: payload(event), delegate: delegate))
		}
		for key in ["conversation_id", "crm_id", "sip_identity"] {
			var data = payload("livechat.message"); data.removeValue(forKey: key)
			XCTAssertNil(Mango9MessagePushRoute(userInfo: data, delegate: delegate))
		}
		var data = payload("livechat.message"); data["conversation_id"] = "../sms"
		XCTAssertNil(Mango9MessagePushRoute(userInfo: data, delegate: delegate))
	}
	@MainActor func testColdStartQueuePersistsUntilConsumedAndLatestTapWins() throws {
		let inbox = Mango9MessagePushInbox(), delegate = AppDelegate()
		let old = inbox.begin(), current = inbox.begin()
		let live = try XCTUnwrap(Mango9MessagePushRoute(userInfo: payload("livechat.message"), delegate: delegate))
		let sms = try XCTUnwrap(Mango9MessagePushRoute(userInfo: payload("sms.received"), delegate: delegate))
		inbox.publish(live, request: current)
		inbox.publish(sms, request: old)
		XCTAssertEqual(inbox.pending?.route.tab, .live)
		inbox.consume(old); XCTAssertEqual(inbox.pending?.id, current)
		inbox.consume(current); XCTAssertNil(inbox.pending)
		let repeated = inbox.begin(); inbox.publish(live, request: repeated)
		XCTAssertEqual(inbox.pending?.id, repeated)
	}
	@MainActor func testScopeCannotOpenSameConversationInDifferentAccount() throws {
		let target = try XCTUnwrap(Mango9MessagePushRoute(userInfo: payload("livechat.message"), delegate: AppDelegate()))
		func session(_ crm: String, _ sip: String) -> Mango9Session {
			Mango9Session(crmId: crm, crmBaseUrl: "https://tenant.example.invalid", crmApiBaseUrl: "https://tenant.example.invalid/app/api/v2",
				userId: "7", parentClientId: "7", role: "client", loginId: "fixture@example.invalid", displayName: "Fixture",
				accessToken: "test", refreshToken: "test", smsChatApi: "https://tenant.example.invalid/sms_chat_api", connectWebsocket: "",
				enrollmentExpiresAt: .distantFuture, sipIdentity: sip)
		}
		XCTAssertTrue(target.matches(session("tenant", identity)))
		XCTAssertFalse(target.matches(session("other", identity)))
		XCTAssertFalse(target.matches(session("tenant", "sip:8@tenant.example.invalid")))
	}
}
