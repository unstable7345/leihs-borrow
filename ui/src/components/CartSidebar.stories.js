import React from 'react'
import { action } from '@storybook/addon-actions'
import CartSidebar from './CartSidebar'
import PageLayout from './PageLayout'
import Topnav from './Topnav'

export default {
  title: 'Design Components/Navigation/CartSidebar',
  component: CartSidebar,
  parameters: { layout: 'fullscreen' }
}

const imgSrc = require('../../static/example-images/models/4f64adb0-6325-4eb1-bf36-8a73a986ed4b.jpg')

const items = [
  { id: '1', name: 'Canon EOS R6', imgSrc, info: '12/01/2027 – 14/01/2027', quantity: 2 },
  { id: '2', name: 'Buc 1', info: '13/01/2027, 10:00–12:00', quantity: 1, canAdd: false },
  { id: '3', name: 'A tripod with a rather long name', info: '01/01/2027', isInvalid: true, quantity: 1 },
  { id: '4', name: 'Microphone', info: '12/01/2027', quantity: 3, message: 'No more available' }
]

const txt = { goToCart: 'Go to cart', addOne: 'Add one', removeOne: 'Remove one', remove: 'Remove from cart' }

export const cartSidebar = () => (
  <PageLayout
    topBar={<Topnav cartItemCount={7} mainMenuItems={[{ label: 'Nav 1', selected: true }, { label: 'Nav 2' }]} />}
    sideBar={
      <CartSidebar
        title="Cart"
        summary="7 items"
        warning="1 invalid item"
        cartHref="#cart"
        items={items}
        onAdd={action('add')}
        onRemove={action('remove')}
        txt={txt}
      />
    }
  >
    <PageLayout.ContentContainer>
      <PageLayout.Header title="CartSidebar" />
      <p className="text-muted">
        The cart at the right edge of the page, for large screens. The minus button becomes a trash can for the last
        one.
      </p>
    </PageLayout.ContentContainer>
  </PageLayout>
)
