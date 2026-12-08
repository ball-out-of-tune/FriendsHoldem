package com.lanholdem.core.rules

data class BlindSeats(val smallBlindSeat: Int, val bigBlindSeat: Int)

object TableOrder {
    fun blindSeats(occupiedSeats: Collection<Int>, dealerSeat: Int): BlindSeats {
        val seats = validatedSeats(occupiedSeats, dealerSeat)
        return if (seats.size == 2) {
            BlindSeats(dealerSeat, nextSeat(seats, dealerSeat))
        } else {
            val small = nextSeat(seats, dealerSeat)
            BlindSeats(small, nextSeat(seats, small))
        }
    }

    fun preFlopFirstToAct(occupiedSeats: Collection<Int>, dealerSeat: Int): Int {
        val seats = validatedSeats(occupiedSeats, dealerSeat)
        val blinds = blindSeats(seats, dealerSeat)
        return if (seats.size == 2) dealerSeat else nextSeat(seats, blinds.bigBlindSeat)
    }

    fun postFlopFirstToAct(occupiedSeats: Collection<Int>, dealerSeat: Int): Int {
        val seats = validatedSeats(occupiedSeats, dealerSeat)
        return nextSeat(seats, dealerSeat)
    }

    fun preFlopActionOrder(occupiedSeats: Collection<Int>, dealerSeat: Int): List<Int> {
        val seats = validatedSeats(occupiedSeats, dealerSeat)
        return orderStartingAt(seats, preFlopFirstToAct(seats, dealerSeat))
    }

    fun postFlopActionOrder(occupiedSeats: Collection<Int>, dealerSeat: Int): List<Int> {
        val seats = validatedSeats(occupiedSeats, dealerSeat)
        return orderStartingAt(seats, postFlopFirstToAct(seats, dealerSeat))
    }

    fun nextDealerSeat(occupiedSeats: Collection<Int>, dealerSeat: Int): Int =
        nextSeat(validatedSeats(occupiedSeats, dealerSeat), dealerSeat)

    private fun validatedSeats(occupiedSeats: Collection<Int>, dealerSeat: Int): List<Int> {
        require(occupiedSeats.size in 2..9) { "Hold'em requires 2 to 9 occupied seats" }
        require(occupiedSeats.all { it >= 0 }) { "Seats cannot be negative" }
        require(occupiedSeats.distinct().size == occupiedSeats.size) { "Seats must be unique" }
        require(dealerSeat in occupiedSeats) { "Dealer seat must be occupied" }
        return occupiedSeats.sorted()
    }

    private fun nextSeat(seats: List<Int>, seat: Int): Int {
        val index = seats.indexOf(seat)
        require(index >= 0) { "Seat $seat is not occupied" }
        return seats[(index + 1) % seats.size]
    }

    private fun orderStartingAt(seats: List<Int>, first: Int): List<Int> {
        val index = seats.indexOf(first)
        return List(seats.size) { seats[(index + it) % seats.size] }
    }
}
