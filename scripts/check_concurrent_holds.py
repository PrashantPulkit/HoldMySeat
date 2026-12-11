#!/usr/bin/env python3
"""Race multiple clients for one available seat and verify a single winner."""

import argparse
import json
import sys
import threading
import uuid
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen


TAKEN_STATES = {"booked", "held_me", "held_other"}


def decode_body(raw):
    if not raw:
        return None
    text = raw.decode("utf-8")
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        return text


def request_json(url, user_id, method="GET", payload=None):
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {"X-User-Id": user_id}
    if payload is not None:
        headers["Content-Type"] = "application/json"
    request = Request(url, data=data, headers=headers, method=method)
    try:
        with urlopen(request, timeout=30) as response:
            return response.status, decode_body(response.read())
    except HTTPError as error:
        return error.code, decode_body(error.read())
    except URLError as error:
        raise RuntimeError(f"Request to {url} failed: {error.reason}") from error


def creates_lonely_seat(seats, candidate):
    seats_by_position = {
        (seat["row"], int(seat["number"])): seat
        for seat in seats
    }
    taken = {
        seat["id"]
        for seat in seats
        if seat["state"] in TAKEN_STATES
    }
    after_hold = taken | {candidate["id"]}

    def is_lonely(seat, taken_ids):
        row = seat["row"]
        number = int(seat["number"])
        left = seats_by_position.get((row, number - 1))
        right = seats_by_position.get((row, number + 1))
        left_taken = left is None or left["id"] in taken_ids
        right_taken = right is None or right["id"] in taken_ids
        return left_taken and right_taken

    for seat in seats:
        if seat["state"] != "available" or seat["id"] in after_hold:
            continue
        if not is_lonely(seat, taken) and is_lonely(seat, after_hold):
            return True
    return False


def choose_seat(seats, requested_id):
    available = [seat for seat in seats if seat["state"] == "available"]
    if requested_id:
        seat = next((item for item in seats if item["id"] == requested_id), None)
        if seat is None:
            raise ValueError(f"Seat ID {requested_id!r} was not returned by GET /seats")
        if seat["state"] != "available":
            raise ValueError(f"Seat {seat['row']}{seat['number']} is not available")
        if creates_lonely_seat(seats, seat):
            raise ValueError(f"Holding {seat['row']}{seat['number']} would leave a seat lonely")
        return seat

    for seat in available:
        if not creates_lonely_seat(seats, seat):
            return seat
    raise ValueError("No available seat can be held without creating a lonely seat")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", default="http://localhost:8080", help="Application base URL")
    parser.add_argument("--requests", type=int, default=50, help="Number of simultaneous requests")
    parser.add_argument("--seat-id", help="Optional API seat UUID; otherwise choose a safe available seat")
    args = parser.parse_args()
    if args.requests < 2 or args.requests > 100:
        parser.error("--requests must be between 2 and 100")

    base_url = args.url.rstrip("/")
    status, seats = request_json(
        base_url + "/seats",
        "concurrency-check-" + str(uuid.uuid4()),
    )
    if status != 200 or not isinstance(seats, list):
        raise RuntimeError(f"GET /seats failed with status {status}: {seats}")

    seat = choose_seat(seats, args.seat_id)
    seat_id = seat["id"]
    barrier = threading.Barrier(args.requests)

    def try_hold(index):
        user_id = f"concurrency-check-{index}-{uuid.uuid4()}"
        try:
            barrier.wait(timeout=20)
            status, body = request_json(
                base_url + "/holds",
                user_id,
                method="POST",
                payload={"seatIds": [seat_id]},
            )
            hold_id = body.get("holdId") if status == 201 and isinstance(body, dict) else None
            return {"status": status if status != 201 or hold_id else 0,
                    "body": body, "hold_id": hold_id, "user_id": user_id}
        except (threading.BrokenBarrierError, RuntimeError) as error:
            return {"status": 0, "body": str(error), "hold_id": None, "user_id": user_id}

    with ThreadPoolExecutor(max_workers=args.requests) as executor:
        results = list(executor.map(try_hold, range(args.requests)))

    counts = Counter(result["status"] for result in results)
    print(f"Seat: {seat['row']}{seat['number']} (API ID {seat_id})")
    print(f"Requests: {args.requests}")
    print(f"Created (201): {counts[201]}")
    print(f"Conflicts (409): {counts[409]}")
    other_results = [result for result in results if result["status"] not in (201, 409)]
    for result in other_results:
        print(f"Unexpected status {result['status']}: {result['body']}")

    cleanup_ok = True
    for result in results:
        if result["hold_id"] is None:
            continue
        cancel_status, body = request_json(
            base_url + "/holds/" + result["hold_id"],
            result["user_id"],
            method="DELETE",
        )
        if cancel_status != 204:
            cleanup_ok = False
            print(f"Could not cancel successful hold: {cancel_status} {body}")

    passed = counts[201] == 1 and counts[409] == args.requests - 1 and not other_results and cleanup_ok
    print("PASS: exactly one request acquired the seat." if passed
          else "FAIL: expected one 201 and all other requests to receive 409.")
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
