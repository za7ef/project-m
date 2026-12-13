// Copyright © 2026 za7ef
import XCTest
@testable import ProjectM

final class GameTests: XCTestCase {
    func testChessPerftStart() { XCTAssertEqual(Chess().perft(3), 8902) }
    // "Kiwipete": castling, en passant, promotions, pins
    func testChessPerftKiwipete() {
        XCTAssertEqual(Chess(fen: "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1")?.perft(2), 2039)
    }
    func testChessPerftPosition3() { XCTAssertEqual(Chess(fen: "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1")?.perft(3), 2812) }
    func testChessPerftPosition4() {
        XCTAssertEqual(Chess(fen: "r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1")?.perft(2), 264)
    }
    func testFoolsMate() {
        let g = Rules.replay(.chess, ["f2f3", "e7e5", "g2g4", "d8h4"])
        XCTAssertEqual(g?.outcome?.winner, 1)
    }
    func testIllegalChessMoveRejected() {
        XCTAssertNil(Rules.replay(.chess, ["e2e5"]))
        XCTAssertNil(Rules.replay(.chess, ["e7e5"]))   // wrong side
    }
    func testTicTacToe() {
        let g = Rules.replay(.ttt, ["0", "3", "1", "4", "2"])
        XCTAssertEqual(g?.outcome?.winner, 0)
        XCTAssertNil(Rules.replay(.ttt, ["0", "0"]))
    }
    func testConnectFour() {
        let g = Rules.replay(.connect4, ["0", "1", "0", "1", "0", "1", "0"])
        XCTAssertEqual(g?.outcome?.winner, 0)
        XCTAssertNil(Rules.replay(.connect4, ["7"]))
    }
}
