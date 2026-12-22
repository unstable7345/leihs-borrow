require "spec_helper"
require_relative "graphql_helper"

describe "orders" do
  before :example do
    SystemAndSecuritySettings.first.update(external_base_url: LEIHS_BORROW_HTTP_BASE_URL)
  end

  let(:user) do
    FactoryBot.create(
      :user,
      id: "8c360361-f70c-4b31-a271-b4050d4b9d26",
      language_locale: "de-CH"
    )
  end

  let(:user_2) do
    FactoryBot.create(
      :user,
      id: "0f80bd58-6f44-4d64-8179-082f5ffb1d91"
    )
  end

  let(:inventory_pool_1) do
    FactoryBot.create(
      :inventory_pool,
      id: "8633ce17-37da-4802-a377-66ca78291d0a",
      deliver_received_order_emails: true
    )
  end

  let(:inventory_pool_2) do
    FactoryBot.create(
      :inventory_pool,
      id: "4e2f1362-0891-4df7-b760-16a2a8d3373f",
      is_active: false,
      deliver_received_order_emails: true
    )
  end

  let(:inventory_pool_3) do
    FactoryBot.create(
      :inventory_pool,
      id: "cf623c28-a322-4830-8d7b-e1de077ec055",
      deliver_received_order_emails: true
    )
  end

  let(:model_1) do
    FactoryBot.create(:leihs_model,
      id: "98d398e7-08b3-49d4-807c-42a3eac07de9")
  end

  let(:model_2) do
    FactoryBot.create(:leihs_model,
      id: "34d2f947-1ec1-474c-9afd-4b71b6c1d966")
  end

  let(:model_3) do
    FactoryBot.create(:leihs_model,
      id: "fd3cef3d-578c-4409-b814-eb20a46da21d")
  end

  before(:example) do
    FactoryBot.create(:direct_access_right,
      inventory_pool: inventory_pool_1,
      user: user)

    FactoryBot.create(:direct_access_right,
      inventory_pool: inventory_pool_2,
      user: user)

    FactoryBot.create(:direct_access_right,
      inventory_pool: inventory_pool_3,
      user: user)

    FactoryBot.create(:direct_access_right,
      inventory_pool: inventory_pool_1,
      user: user_2)
  end

  context "create" do
    it "succeeds" do
      model_1.add_item(
        FactoryBot.create(:item,
          is_borrowable: true,
          responsible: inventory_pool_1)
      )

      model_1.add_item(
        FactoryBot.create(:item,
          is_borrowable: true,
          responsible: inventory_pool_3)
      )

      model_2.add_item(
        FactoryBot.create(:item,
          is_borrowable: true,
          responsible: inventory_pool_3)
      )

      start_date = Date.tomorrow
      end_date = start_date + 1.day

      FactoryBot.create(:reservation,
        id: "100ffcc9-5401-415b-9185-5fffa8e5c526",
        leihs_model: model_1,
        inventory_pool: inventory_pool_1,
        start_date: start_date,
        end_date: end_date,
        user: user)
      FactoryBot.create(:reservation,
        id: "20fbda2e-9265-4728-8e70-418c2b348d8a",
        leihs_model: model_1,
        inventory_pool: inventory_pool_3,
        start_date: start_date,
        end_date: end_date,
        user: user)
      FactoryBot.create(:reservation,
        id: "bf7080fb-2118-472e-8cff-50a51d648389",
        leihs_model: model_2,
        inventory_pool: inventory_pool_3,
        start_date: start_date,
        end_date: end_date,
        user: user)

      q = <<-GRAPHQL
        mutation(
          $purpose: NonEmptyText!
          $title: NonEmptyText!
        ) {
          submitOrder(
            purpose: $purpose
            title: $purpose
          ) {
            purpose
            state
            reservations(
              orderBy: [{attribute: ID, direction: ASC}]
            ) {
              id
            }
            subOrdersByPool(
              orderBy: [{attribute: INVENTORY_POOL_ID, direction: ASC}]
            ) {
              inventoryPool {
                id
              }
              reservations(
                orderBy: [{attribute: ID, direction: ASC}]
              ) {
                id
                status
              }
              state
            }
          }
        }
      GRAPHQL

      purpose = Faker::Lorem.sentence

      vars = {
        purpose: purpose
      }

      result = query(q, user.id, vars).deep_symbolize_keys
      expect(result[:data]).to eq({
        submitOrder: {
          purpose: purpose,
          state: ["SUBMITTED"],
          reservations: [
            {id: "100ffcc9-5401-415b-9185-5fffa8e5c526"},
            {id: "20fbda2e-9265-4728-8e70-418c2b348d8a"},
            {id: "bf7080fb-2118-472e-8cff-50a51d648389"}
          ],
          subOrdersByPool: [
            {inventoryPool: {id: "8633ce17-37da-4802-a377-66ca78291d0a"},
             reservations: [
               {id: "100ffcc9-5401-415b-9185-5fffa8e5c526",
                status: "SUBMITTED"}
             ],
             state: "SUBMITTED"},
            {inventoryPool: {id: "cf623c28-a322-4830-8d7b-e1de077ec055"},
             reservations: [
               {id: "20fbda2e-9265-4728-8e70-418c2b348d8a",
                status: "SUBMITTED"},
               {id: "bf7080fb-2118-472e-8cff-50a51d648389",
                status: "SUBMITTED"}
             ],
             state: "SUBMITTED"}
          ]
        }
      })
      expect(result[:errors]).to be_nil
      expect(Email.count).to eq 4

      expect(Email.find(inventory_pool_id: inventory_pool_1.id,
        to_address: inventory_pool_1.email,
        from_address: inventory_pool_1.email,
        subject: "[leihs] New order")).to be
      expect(Email.find(inventory_pool_id: inventory_pool_3.id,
        to_address: inventory_pool_3.email,
        from_address: inventory_pool_3.email,
        subject: "[leihs] New order")).to be

      expect(Email.find(user_id: user.id,
        to_address: user.email,
        from_address: inventory_pool_1.email,
        subject: "Wir haben Ihre Bestellung erhalten")).to be
      expect(Email.find(user_id: user.id,
        to_address: user.email,
        from_address: inventory_pool_3.email,
        subject: "Wir haben Ihre Bestellung erhalten")).to be

      expect(Email.find(subject: "[leihs] New order",
        inventory_pool_id: inventory_pool_1.id,
        source_pool_id: inventory_pool_1.id)).to be
      expect(Email.find(subject: "[leihs] New order",
        inventory_pool_id: inventory_pool_3.id,
        source_pool_id: inventory_pool_3.id)).to be
      expect(Email.find(subject: "Wir haben Ihre Bestellung erhalten",
        from_address: inventory_pool_1.email,
        source_pool_id: inventory_pool_1.id)).to be
      expect(Email.find(subject: "Wir haben Ihre Bestellung erhalten",
        from_address: inventory_pool_3.email,
        source_pool_id: inventory_pool_3.id)).to be
    end

    it "fails due to availability validation" do
      timeout_minutes_setting = 1
      Settings.first.update(timeout_minutes: timeout_minutes_setting)

      2.times do
        model_3.add_item(
          FactoryBot.create(:item,
            is_borrowable: true,
            responsible: inventory_pool_1)
        )
      end

      2.times do
        FactoryBot.create(:reservation,
          leihs_model: model_3,
          inventory_pool: inventory_pool_1,
          start_date: Date.tomorrow,
          end_date: Date.tomorrow + 1.day,
          user: user)
      end

      sleep(timeout_minutes_setting + 1)

      FactoryBot.create(:reservation,
        leihs_model: model_3,
        inventory_pool: inventory_pool_1,
        start_date: Date.tomorrow,
        end_date: Date.tomorrow + 1.day,
        user: user_2)

      q = <<-GRAPHQL
        mutation(
          $purpose: NonEmptyText!
          $title: NonEmptyText!
        ) {
          submitOrder(
            purpose: $purpose
            title: $purpose
          ) {
            purpose
          }
        }
      GRAPHQL

      purpose = Faker::Lorem.sentence

      vars = {
        purpose: purpose
      }

      result = query(q, user.id, vars).deep_symbolize_keys
      expect(result[:errors].map { |e| e[:message] })
        .to include "Some reserved quantities are not available anymore."
    end
  end

  context "cancel" do
    it "succeeds" do
      o, po1, r = nil
      database.transaction do
        o = FactoryBot.create(:order, user: user)
        po1 = FactoryBot.create(:pool_order,
          user: user,
          inventory_pool: inventory_pool_1,
          state: :submitted,
          order: o)
        r = FactoryBot.create(:reservation,
          user: user,
          order: po1,
          status: :submitted,
          inventory_pool: inventory_pool_1)
        po2 = FactoryBot.create(:pool_order,
          user: user,
          inventory_pool: inventory_pool_2,
          state: :submitted,
          order: o)
        r = FactoryBot.create(:reservation,
          user: user,
          order: po2,
          status: :submitted,
          inventory_pool: inventory_pool_2)
      end

      q = <<-GRAPHQL
        mutation($id: UUID!) {
          cancelOrder(id: $id) {
            id
            state
          }
        }
      GRAPHQL

      vars = {id: o.id}

      result = query(q, user.id, vars).deep_symbolize_keys
      expect(result[:data]).to eq({
        cancelOrder: {
          id: o.id,
          state: ["CANCELED"]
        }
      })
    end

    context "what is pending" do
      let(:q) do
        <<-GRAPHQL
          mutation($id: UUID!) {
            cancelOrder(id: $id) {
              id
              refinedRentalState
              totalQuantity
              canceledQuantity
            }
          }
        GRAPHQL
      end

      let(:order) { FactoryBot.create(:order, user: user) }

      def pool_order(state, pool: inventory_pool_1)
        FactoryBot.create(:pool_order, user: user, inventory_pool: pool, state: state, order: order,
          purpose: "Recording")
      end

      def reservation(pool_order, status, **attrs)
        FactoryBot.create(:reservation, user: user, order: pool_order, status: status,
          inventory_pool: pool_order.inventory_pool, leihs_model: model_1, **attrs)
      end

      def item(pool = inventory_pool_1)
        FactoryBot.create(:item, is_borrowable: true, responsible: pool, leihs_model: model_1)
      end

      def handed_over(pool_order)
        contract = Contract.create_with_disabled_triggers(
          SecureRandom.uuid, user.id, pool_order.inventory_pool.id, "open"
        )
        reservation(pool_order, "signed", contract: contract, item: item)
      end

      def row(reservation)
        database[:reservations].where(id: reservation.id).first
      end

      def order_of(reservation)
        database[:orders].where(id: row(reservation)[:order_id]).first
      end

      before { InventoryPool.all.each { |pool| pool.update(deliver_received_order_emails: true) } }

      it "leaves alone what was handed over" do
        po, signed, approved = nil
        database.transaction do
          po = pool_order("approved")
          signed = handed_over(po)
          approved = reservation(po, "approved", item: item,
            start_date: Date.today + 7, end_date: Date.today + 7)
        end

        result = query(q, user.id, {id: order.id}).deep_symbolize_keys
        expect(result[:errors]).to be_nil
        rental = result.dig(:data, :cancelOrder)
        expect(rental[:refinedRentalState]).to match_array ["TO_RETURN", "CANCELED"]
        expect(rental).to include(totalQuantity: 2, canceledQuantity: 1)

        expect(row(signed)).to include(status: "signed", order_id: po.id)
        expect(row(signed)[:item_id]).not_to be_nil
        expect(order_of(signed)[:state]).to eq "approved"

        expect(row(approved)).to include(status: "canceled", item_id: nil)
        expect(order_of(approved)).to include(state: "canceled", customer_order_id: order.id,
          inventory_pool_id: inventory_pool_1.id, purpose: "Recording")

        # the notice lists only what was canceled
        mails = database[:emails].where(template: "canceled").all
        expect(mails.count).to eq 1
        expect(mails.first[:subject]).to include "partly canceled"
        expect(mails.first[:body]).to include((Date.today + 7).strftime("%d/%m/%Y"))
        expect(mails.first[:body].scan(" × ").count).to eq 1

        again = query(q, user.id, {id: order.id}).deep_symbolize_keys
        expect(again[:errors].map { |e| e[:message] })
          .to include "Nothing of the order can be canceled anymore."
      end

      it "leaves alone what has expired" do
        expired, approved = nil
        database.transaction do
          po = pool_order("approved")
          expired = reservation(po, "approved", start_date: Date.today - 3, end_date: Date.today - 2)
          approved = reservation(po, "approved")
        end

        result = query(q, user.id, {id: order.id}).deep_symbolize_keys
        expect(result[:errors]).to be_nil
        expect(row(expired)[:status]).to eq "approved"
        expect(row(approved)[:status]).to eq "canceled"
      end

      it "leaves alone what another pool rejected" do
        rejected, submitted, po = nil
        database.transaction do
          po = pool_order("submitted")
          submitted = reservation(po, "submitted")
          rejected = reservation(pool_order("rejected", pool: inventory_pool_2), "rejected")
        end

        result = query(q, user.id, {id: order.id}).deep_symbolize_keys
        expect(result[:errors]).to be_nil
        expect(row(rejected)[:status]).to eq "rejected"
        expect(order_of(rejected)[:state]).to eq "rejected"
        # a pool order canceled as a whole stays the same one
        expect(row(submitted)).to include(status: "canceled", order_id: po.id)
        expect(database[:orders].where(customer_order_id: order.id).count).to eq 2
        # not approved yet, so no notice
        expect(database[:emails].where(template: "canceled").count).to eq 0
      end

      it "fails when nothing is pending" do
        signed = nil
        database.transaction { signed = handed_over(pool_order("approved")) }

        result = query(q, user.id, {id: order.id}).deep_symbolize_keys
        expect(result[:errors].map { |e| e[:message] })
          .to include "Nothing of the order can be canceled anymore."
        expect(row(signed)[:status]).to eq "signed"
      end

      context "choosing reservations" do
        let(:q) do
          <<-GRAPHQL
            mutation($id: UUID!, $reservationIds: [UUID!]) {
              cancelOrder(id: $id, reservationIds: $reservationIds) {
                id
                refinedRentalState
                totalQuantity
                canceledQuantity
              }
            }
          GRAPHQL
        end

        def cancel(*reservations)
          query(q, user.id, {id: order.id, reservationIds: reservations.map(&:id)}).deep_symbolize_keys
        end

        def messages(result)
          result[:errors].map { |e| e[:message] }
        end

        it "cancels one day and leaves the others, until none is left" do
          po, days = nil
          database.transaction do
            po = pool_order("approved")
            days = [1, 5, 6].map do |n|
              reservation(po, "approved", item: item, start_date: Date.today + n, end_date: Date.today + n)
            end
          end

          result = cancel(days[0])
          expect(result[:errors]).to be_nil
          expect(result.dig(:data, :cancelOrder)).to include(
            refinedRentalState: match_array(["TO_PICKUP", "CANCELED"]), totalQuantity: 3, canceledQuantity: 1
          )
          expect(row(days[0])).to include(status: "canceled", item_id: nil)
          expect(order_of(days[0])).to include(state: "canceled", customer_order_id: order.id)
          days[1..].each do |r|
            expect(row(r)).to include(status: "approved", order_id: po.id)
            expect(row(r)[:item_id]).not_to be_nil
          end
          mails = database[:emails].where(template: "canceled")
          expect(mails.count).to eq 1
          expect(mails.first[:subject]).to include "partly canceled"
          expect(mails.first[:body].scan(" × ").count).to eq 1

          result = cancel(*days[1..])
          expect(result.dig(:data, :cancelOrder, :refinedRentalState)).to eq ["CANCELED"]
          expect(order_of(days[1])).to include(id: po.id, state: "canceled")
        end

        it "cancels part of an order in approval" do
          po, first, second = nil
          database.transaction do
            po = pool_order("submitted")
            first = reservation(po, "submitted")
            second = reservation(po, "submitted")
          end

          expect(cancel(first)[:errors]).to be_nil
          expect(row(first)[:status]).to eq "canceled"
          expect(row(second)).to include(status: "submitted", order_id: po.id)
          expect(order_of(second)[:state]).to eq "submitted"
          expect(database[:emails].where(template: "canceled").count).to eq 0
        end

        it "cancels nothing when one of them can't be canceled" do
          signed, approved, foreign = nil
          database.transaction do
            po = pool_order("approved")
            signed = handed_over(po)
            approved = reservation(po, "approved")
            other = FactoryBot.create(:pool_order, user: user, inventory_pool: inventory_pool_1,
              state: "approved", order: FactoryBot.create(:order, user: user))
            foreign = reservation(other, "approved")
          end

          [signed, foreign].each do |r|
            expect(messages(cancel(approved, r)))
              .to include "Some of the reservations can't be canceled anymore."
          end
          expect(messages(cancel)).to include "No reservation of the order was chosen."
          expect(row(signed)[:status]).to eq "signed"
          expect(row(approved)[:status]).to eq "approved"
          expect(row(foreign)[:status]).to eq "approved"
        end
      end
    end
  end

  it "get one" do
    model_1.add_item(
      FactoryBot.create(:item,
        is_borrowable: true,
        responsible: inventory_pool_1)
    )

    model_2.add_item(
      FactoryBot.create(:item,
        is_borrowable: true,
        responsible: inventory_pool_2)
    )

    purpose = Faker::Lorem.sentence

    order = nil
    database.transaction do
      order = FactoryBot.create(:order,
        id: "84391a0b-2a55-43f9-bf6d-bb144a2aaf96",
        user: user,
        purpose: purpose)

      pool_order_1 = FactoryBot.create(:pool_order,
        order: order,
        inventory_pool: inventory_pool_1,
        user: user,
        state: "submitted",
        purpose: purpose)

      FactoryBot.create(:reservation,
        id: "02b76d67-30ad-41e3-b747-6b573178c85b",
        leihs_model: model_1,
        inventory_pool: inventory_pool_1,
        order: pool_order_1,
        status: "submitted",
        user: user)

      pool_order_2 = FactoryBot.create(:pool_order,
        order: order,
        inventory_pool: inventory_pool_2,
        user: user,
        state: "approved",
        purpose: purpose)

      FactoryBot.create(:reservation,
        id: "9be3e33c-5c56-4456-9f13-de948d06d8c4",
        leihs_model: model_1,
        inventory_pool: inventory_pool_2,
        order: pool_order_2,
        status: "approved",
        user: user)
    end

    q = <<-GRAPHQL
      query {
        rental(id: "#{order.id}") {
          state
          subOrdersByPool {
            inventoryPool {
              id
              isActive
            }
          }
        }
      }
    GRAPHQL

    result = query(q, user.id).deep_symbolize_keys
    expect(result).to eq(
      {data:
       {rental:
         {state: ["APPROVED", "SUBMITTED"],
          subOrdersByPool: [
            {inventoryPool: {id: inventory_pool_1.id, isActive: true}},
            {inventoryPool: {id: inventory_pool_2.id, isActive: false}}
          ]}}}
    )
    expect(result[:errors]).to be_nil
  end

  it "filter according to states" do
    model_1.add_item(
      FactoryBot.create(:item,
        is_borrowable: true,
        responsible: inventory_pool_1)
    )

    model_2.add_item(
      FactoryBot.create(:item,
        is_borrowable: true,
        responsible: inventory_pool_2)
    )

    purpose = Faker::Lorem.sentence

    database.transaction do
      order = FactoryBot.create(:order,
        id: "bfc6a513-1e84-48df-b321-fe1b2eec9070",
        user: user,
        purpose: purpose)

      pool_order_1 = FactoryBot.create(:pool_order,
        order: order,
        inventory_pool: inventory_pool_1,
        user: user,
        state: "approved",
        purpose: purpose)

      FactoryBot.create(:reservation,
        id: "b0be21cc-cd21-4e4e-a22e-6a21b03e6f38",
        leihs_model: model_1,
        inventory_pool: inventory_pool_1,
        order: pool_order_1,
        status: "approved",
        user: user)

      pool_order_2 = FactoryBot.create(:pool_order,
        order: order,
        inventory_pool: inventory_pool_2,
        user: user,
        state: "rejected",
        purpose: purpose)

      FactoryBot.create(:reservation,
        id: "8ef38e22-3f7f-48b4-8244-4194c70855fe",
        leihs_model: model_1,
        inventory_pool: inventory_pool_2,
        order: pool_order_2,
        status: "rejected",
        user: user)
    end

    database.transaction do
      order = FactoryBot.create(:order,
        id: "84391a0b-2a55-43f9-bf6d-bb144a2aaf96",
        user: user,
        purpose: purpose)

      pool_order_1 = FactoryBot.create(:pool_order,
        order: order,
        inventory_pool: inventory_pool_1,
        user: user,
        state: "submitted",
        purpose: purpose)

      FactoryBot.create(:reservation,
        id: "02b76d67-30ad-41e3-b747-6b573178c85b",
        leihs_model: model_1,
        inventory_pool: inventory_pool_1,
        order: pool_order_1,
        status: "submitted",
        user: user)

      pool_order_2 = FactoryBot.create(:pool_order,
        order: order,
        inventory_pool: inventory_pool_2,
        user: user,
        state: "approved",
        purpose: purpose)

      FactoryBot.create(:reservation,
        id: "9be3e33c-5c56-4456-9f13-de948d06d8c4",
        leihs_model: model_1,
        inventory_pool: inventory_pool_2,
        order: pool_order_2,
        status: "approved",
        user: user)
    end

    q = <<-GRAPHQL
      query {
        rentals(
          states: [APPROVED, SUBMITTED]
          orderBy: [{attribute: ID, direction: ASC}]
        ) {
          edges {
            node {
              id
              state
            }
          }
        }
      }
    GRAPHQL

    result = query(q, user.id).deep_symbolize_keys
    result.dig(:data, :rentals, :edges).each do |o|
      o[:node][:state] = o[:node][:state].to_set
    end
    expect(result[:data]).to eq({
      rentals: {
        edges: [
          {node: {id: "84391a0b-2a55-43f9-bf6d-bb144a2aaf96",
                  state: Set["SUBMITTED", "APPROVED"]}}
        ]
      }
    })
    expect(result[:errors]).to be_nil
  end
end
