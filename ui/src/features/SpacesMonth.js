import React from 'react'
import PropTypes from 'prop-types'
import { isBefore, isSameDay } from 'date-fns'
import { Calendar } from '@leihs/calendar'

// A month to jump to any of its days, like the small calendar beside the day
// view of Outlook. Days when all spaces are closed are marked, but can still
// be chosen (the day view says why they are closed). Days with a reservation of the user
// have a dot. It starts at the month of
// `date`; mount it again (key) to go back to that month.

const SpacesMonth = ({ date, minDate, locale, closedDay, reservedDay, onChange, onShownMonthChange, txt }) => {
  // the reason, "" when it has none, null when the day is open or can't be
  // chosen anyway
  const closedInfo = day =>
    !closedDay || (minDate && isBefore(day, minDate) && !isSameDay(day, minDate)) ? null : closedDay(day)

  return (
    <div className="leihs-calendar spaces-month">
      <Calendar
        displayMode="date"
        className="w-100"
        locale={locale}
        date={date}
        minDate={minDate}
        onChange={onChange}
        onShownDateChange={onShownMonthChange}
        dayConfigGetter={day => (closedInfo(day) === null ? null : { customClassNames: 'spaces-month__closed' })}
        dayContentRenderer={day => {
          const info = closedInfo(day)
          const reserved = !!reservedDay && reservedDay(day)
          if (info === null && !reserved) return null
          const closed = info === null ? null : [txt.closed, info].filter(Boolean).join(': ')
          return (
            <>
              <span title={[reserved && txt.yours, closed].filter(Boolean).join(' · ')}>{day.getDate()}</span>
              {reserved && <i className="spaces-month__dot" role="img" aria-label={txt.yours} />}
            </>
          )
        }}
        ariaLabels={{ prevButton: txt.previousMonth, nextButton: txt.nextMonth }}
        weekdayDisplayFormat="EEEEEE"
        showDateDisplay={false}
        showMonthAndYearPickers={false}
        // always six weeks: the height stays from month to month
        fixedHeight
      />
    </div>
  )
}

SpacesMonth.propTypes = {
  /** the day chosen */
  date: PropTypes.instanceOf(Date).isRequired,
  /** the first day that can be chosen */
  minDate: PropTypes.instanceOf(Date),
  /** date-fns locale */
  locale: PropTypes.object,
  /** (date) => null when open, otherwise why it is closed ("" without a reason) */
  closedDay: PropTypes.func,
  /** (date) => whether the user has a reservation that day */
  reservedDay: PropTypes.func,
  /** called with the day chosen */
  onChange: PropTypes.func.isRequired,
  /** called with a day of the month now shown */
  onShownMonthChange: PropTypes.func,
  txt: PropTypes.shape({
    closed: PropTypes.string,
    yours: PropTypes.string,
    previousMonth: PropTypes.string,
    nextMonth: PropTypes.string
  }).isRequired
}

export default SpacesMonth
