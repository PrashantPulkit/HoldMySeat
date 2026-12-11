let userId = localStorage.getItem("seatUserId");
if (!userId) {
  userId = crypto.randomUUID();
  localStorage.setItem("seatUserId", userId);
}

let seats = [];
let displaySeatNumbers = new Map();
let selected = new Set();
let activeHold = null;
let confirming = false;
let refreshing = false;

const grid = document.getElementById("grid");
const message = document.getElementById("message");
const timer = document.getElementById("timer");
const paymentStatus = document.getElementById("paymentStatus");
const selectedSeats = document.getElementById("selectedSeats");
const selectionCount = document.getElementById("selectionCount");
const ticketCount = document.getElementById("ticketCount");
const totalAmount = document.getElementById("totalAmount");
const holdButton = document.getElementById("hold");
const confirmButton = document.getElementById("confirm");
const cancelButton = document.getElementById("cancel");
const money = new Intl.NumberFormat("en-IN", {
  style: "currency",
  currency: "INR",
  maximumFractionDigits: 0
});

function headers(extra = {}) {
  return { "X-User-Id": userId, ...extra };
}

function seatById(id) {
  return seats.find(seat => seat.id === id);
}

function seatPosition(seat) {
  return seat.row + (displaySeatNumbers.get(seat.id) ?? seat.number);
}

function bookedSeatLabel(seat) {
  const sourceId = seat.sourceId || seat.id;
  const position = seatPosition(seat);
  return sourceId === position ? position : sourceId + " (" + position + ")";
}

function priceFor(id) {
  const price = Number(seatById(id)?.price);
  return Number.isFinite(price) && price >= 0 ? price : 0;
}

function amountFor(ids) {
  return ids.reduce((total, id) => total + priceFor(id), 0);
}

function shownSeatIds() {
  return activeHold ? activeHold.seatIds : [...selected];
}

function shownAmount() {
  return activeHold ? activeHold.total : amountFor([...selected]);
}

async function refresh() {
  if (refreshing) return;
  refreshing = true;
  try {
    const response = await fetch("/seats", { headers: headers() });
    if (!response.ok) throw new Error("Seat refresh failed");
    seats = await response.json();
    render();
  } catch (_) {
    show("Can't connect to the server.");
  } finally {
    refreshing = false;
  }
}

function findLonelyWarning(ids) {
  const takenStates = new Set(["booked", "held_me", "held_other"]);
  const baseTaken = new Set(seats.filter(seat => takenStates.has(seat.state)).map(seat => seat.id));
  const afterTaken = new Set(baseTaken);
  ids.forEach(id => afterTaken.add(id));

  const seatsByRow = new Map();
  for (const seat of seats) {
    if (!seatsByRow.has(seat.row)) seatsByRow.set(seat.row, new Map());
    seatsByRow.get(seat.row).set(seat.number, seat);
  }

  for (const rowSeats of seatsByRow.values()) {
    for (const seat of rowSeats.values()) {
      if (baseTaken.has(seat.id) || afterTaken.has(seat.id)) continue;
      const left = rowSeats.get(seat.number - 1);
      const right = rowSeats.get(seat.number + 1);
      const lonely = taken =>
        (!left || taken.has(left.id)) && (!right || taken.has(right.id));
      if (!lonely(baseTaken) && lonely(afterTaken)) {
        return "This would leave seat " + seatPosition(seat) + " alone.";
      }
    }
  }
  return null;
}

function render() {
  grid.replaceChildren();
  const seatsByRow = new Map();
  for (const seat of seats) {
    if (!seatsByRow.has(seat.row)) seatsByRow.set(seat.row, []);
    seatsByRow.get(seat.row).push(seat);
  }
  for (const rowSeats of seatsByRow.values()) {
    rowSeats.sort((left, right) => left.number - right.number);
  }
  displaySeatNumbers = new Map();
  for (const rowSeats of seatsByRow.values()) {
    rowSeats.forEach((seat, index) => displaySeatNumbers.set(seat.id, index + 1));
  }

  const rowNames = [...seatsByRow.keys()].sort();
  const maxSeatNumber = Math.max(...[...seatsByRow.values()].map(rowSeats => rowSeats.length));
  if (!rowNames.length || !maxSeatNumber) {
    const empty = document.createElement("p");
    empty.className = "empty-seats";
    empty.textContent = "No seats are available to display.";
    grid.appendChild(empty);
    return;
  }

  for (const letter of rowNames) {
    const row = document.createElement("div");
    row.className = "row";
    row.style.setProperty("--seat-columns", maxSeatNumber);
    const label = document.createElement("div");
    label.className = "row-label";
    label.textContent = letter;
    row.appendChild(label);

    const rowSeats = seatsByRow.get(letter);
    for (let number = 1; number <= maxSeatNumber; number++) {
      const seat = rowSeats[number - 1];
      if (!seat) {
        const gap = document.createElement("span");
        gap.className = "seat-gap";
        gap.setAttribute("aria-hidden", "true");
        row.appendChild(gap);
        continue;
      }

      const button = document.createElement("button");
      button.type = "button";
      button.className = "seat";
      button.textContent = number;
      button.title = seatPosition(seat);
      button.setAttribute("aria-label", seatPosition(seat) + ", " + seat.state.replace("_", " "));
      button.setAttribute("aria-pressed", String(selected.has(seat.id)));
      const state = selected.has(seat.id) ? "selected" : seat.state;
      button.classList.add(state);
      button.disabled = activeHold !== null
        || seat.state === "held_other"
        || seat.state === "booked"
        || seat.state === "unavailable";
      button.addEventListener("click", () => toggleSeat(seat.id));
      row.appendChild(button);
    }
    grid.appendChild(row);
  }

  const ids = shownSeatIds();
  const amount = shownAmount();
  selectionCount.textContent = selected.size + " of 4 selected";
  selectedSeats.textContent = ids.length
    ? ids.map(seatById).filter(Boolean).map(seatPosition).join(", ")
    : "Choose up to four";
  ticketCount.textContent = ids.length + (ids.length === 1 ? " seat" : " seats");
  totalAmount.textContent = money.format(amount);
  confirmButton.textContent = "Pay " + money.format(amount) + " & confirm";
  holdButton.disabled = activeHold !== null || selected.size === 0;
  confirmButton.disabled = activeHold === null || confirming;
  cancelButton.disabled = activeHold === null;
}

function toggleSeat(id) {
  if (activeHold) return;
  if (selected.has(id)) selected.delete(id);
  else if (selected.size < 4) selected.add(id);
  else {
    show("You can select at most 4 seats.");
    return;
  }

  const warning = findLonelyWarning([...selected]);
  show(warning || "");
  paymentStatus.textContent = "";
  render();
}

async function holdSeats() {
  const ids = [...selected];
  if (!ids.length) return;
  const warning = findLonelyWarning(ids);
  if (warning) {
    show(warning);
    return;
  }

  holdButton.disabled = true;
  try {
    const response = await fetch("/holds", {
      method: "POST",
      headers: headers({ "Content-Type": "application/json" }),
      body: JSON.stringify({ seatIds: ids })
    });
    const body = await response.json();
    if (response.status === 409) {
      const taken = ids.map(seatById).filter(Boolean).find(seat =>
        body.error?.includes(seat.sourceId || seat.id));
      show(taken
        ? "Sorry, seat " + seatPosition(taken) + " was just taken by someone else."
        : "One or more seats are no longer available.");
    } else if (!response.ok) {
      show(body.error || "Could not hold these seats.");
    } else {
      activeHold = {
        holdId: body.holdId,
        expiresAt: body.expiresAt,
        seatIds: ids,
        total: amountFor(ids)
      };
      selected.clear();
      show("Seats held. Confirm before the timer ends.");
      paymentStatus.textContent = "";
      render();
      await refresh();
      updateTimer();
    }
  } catch (_) {
    show("Can't connect to the server.");
  } finally {
    if (!activeHold) render();
  }
}

async function confirmHold() {
  if (!activeHold || confirming) return;
  confirming = true;
  const paid = activeHold.total;
  const bookingLabels = activeHold.seatIds
    .map(seatById)
    .filter(Boolean)
    .map(bookedSeatLabel);
  confirmButton.disabled = true;
  try {
    const response = await fetch("/holds/" + activeHold.holdId + "/confirm", {
      method: "POST",
      headers: headers()
    });
    if (response.status === 410) {
      activeHold = null;
      timer.textContent = "";
      paymentStatus.textContent = "";
      show("Your time ran out. The seats are free again.");
    } else if (response.status === 403) {
      show("This hold belongs to someone else.");
    } else if (!response.ok) {
      show("Could not confirm the booking.");
    } else {
      activeHold = null;
      timer.textContent = "";
      show("");
      paymentStatus.textContent = "Paid " + money.format(paid) + " · Booked "
        + bookingLabels.join(", ") + ".";
    }
  } catch (_) {
    show("Can't connect to the server.");
  } finally {
    confirming = false;
    render();
    await refresh();
  }
}

async function cancelHold() {
  if (!activeHold) return;
  try {
    const response = await fetch("/holds/" + activeHold.holdId, {
      method: "DELETE",
      headers: headers()
    });
    if (!response.ok && response.status !== 410) {
      const body = await response.json();
      show(body.error || "Could not cancel this hold.");
      return;
    }
    activeHold = null;
    timer.textContent = "";
    paymentStatus.textContent = "";
    show("Hold cancelled. Your seats are available again.");
    render();
    await refresh();
  } catch (_) {
    show("Can't connect to the server.");
  }
}

function updateTimer() {
  if (!activeHold) {
    timer.textContent = "";
    return;
  }
  const left = new Date(activeHold.expiresAt).getTime() - Date.now();
  if (left <= 0) {
    activeHold = null;
    timer.textContent = "";
    paymentStatus.textContent = "";
    show("Your time ran out. The seats are free again.");
    render();
    refresh();
    return;
  }
  const seconds = Math.ceil(left / 1000);
  timer.textContent = Math.floor(seconds / 60) + ":" + String(seconds % 60).padStart(2, "0") + " left to confirm";
  setTimeout(updateTimer, 250);
}

function show(text) {
  message.textContent = text;
}

holdButton.addEventListener("click", holdSeats);
confirmButton.addEventListener("click", confirmHold);
cancelButton.addEventListener("click", cancelHold);
setInterval(refresh, 2500);
refresh();
