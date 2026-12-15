require "spec_helper"
require_relative "graphql_helper"

describe "guests of a space reservation" do
  let(:pool) { FactoryBot.create(:inventory_pool) }
  let(:user) do
    FactoryBot.create(:user, firstname: "Ana", lastname: "Puig", email: "ana.puig@enti.example")
  end
  let!(:quico) do
    FactoryBot.create(:user, firstname: "Quico", lastname: "Àvila", email: "Quico.Avila@enti.example")
  end
  let!(:outsider) do
    FactoryBot.create(:user, firstname: "Pere", lastname: "Extern", email: "pere@other.example")
  end
  let!(:mailbox) do
    FactoryBot.create(:user, firstname: "Sonido", lastname: "Espacios", email: "so@enti.example")
  end
  let!(:disabled) do
    FactoryBot.create(:user, firstname: "Quim", lastname: "Baixa", email: "quim@enti.example",
      account_enabled: false)
  end

  def model_in_pool(name)
    FactoryBot.create(:leihs_model,
      product: name,
      items: [FactoryBot.create(:item, responsible: pool, is_borrowable: true)])
  end

  let!(:auditorio) { model_in_pool("Auditorio") }
  let!(:camera) { model_in_pool("Camera") }

  before do
    FactoryBot.create(:direct_access_right, inventory_pool: pool, user: user)
    spaces = FactoryBot.create(:category, name: "Espacios",
      children: [FactoryBot.create(:category, name: "Aulas", direct_models: [auditorio])])
    spaces.update(outlook_calendar: "so@enti.example")
    FactoryBot.create(:category, name: "Cameras", direct_models: [camera])
  end

  let(:candidates_query) do
    <<~GRAPHQL
      query($searchTerm: String!) {
        guestCandidates(searchTerm: $searchTerm) { email name }
      }
    GRAPHQL
  end

  def candidates(term)
    result = query(candidates_query, user.id, {searchTerm: term})
    expect(result[:errors]).to be_nil
    result[:data][:guestCandidates]
  end

  it "suggests enabled accounts by name or email, without accents and never the user" do
    expect(candidates("quico")).to eq [{email: "Quico.Avila@enti.example", name: "Quico Àvila"}]
    expect(candidates("avila")).to eq [{email: "Quico.Avila@enti.example", name: "Quico Àvila"}]
    expect(candidates("quico enti")).to eq [{email: "Quico.Avila@enti.example", name: "Quico Àvila"}]
    expect(candidates("quim")).to eq []
    expect(candidates("ana.puig")).to eq []
    expect(candidates("q")).to eq []
    expect(candidates("%")).to eq []
    expect(candidates("sonido")).to eq []
  end

  it "tells the cart which models are spaces" do
    result = query(<<~GRAPHQL, user.id, {ids: [auditorio.id, camera.id]})
      query($ids: [UUID!]) {
        models(ids: $ids, orderBy: [{attribute: NAME, direction: ASC}]) {
          edges { node { name isSpace } }
        }
      }
    GRAPHQL
    expect(result[:errors]).to be_nil
    expect(result[:data][:models][:edges].map { |e| e[:node] }).to eq [
      {name: "Auditorio", isSpace: true},
      {name: "Camera", isSpace: false}
    ]
  end

  context "submitting an order" do
    let!(:space_reservation) do
      FactoryBot.create(:reservation, leihs_model: auditorio, inventory_pool: pool,
        start_date: Date.tomorrow, end_date: Date.tomorrow, user: user)
    end
    let!(:camera_reservation) do
      FactoryBot.create(:reservation, leihs_model: camera, inventory_pool: pool,
        start_date: Date.tomorrow, end_date: Date.tomorrow, user: user)
    end

    let(:submit) do
      <<~GRAPHQL
        mutation($guestEmails: [String!]) {
          submitOrder(purpose: "Tribunal", title: "Tribunal", guestEmails: $guestEmails) { id }
        }
      GRAPHQL
    end

    def guests_of(reservation)
      JSON.parse(database[:reservations].where(id: reservation.id)
        .get(Sequel.lit("array_to_json(guest_emails)::text")))
    end

    it "saves the guests on the space reservations only, normalized" do
      result = query(submit, user.id,
        {guestEmails: [" Quico.Avila@enti.example", "quico.avila@enti.example",
          "nuevo.profe@enti.example", "Ana.Puig@enti.example", "pere@other.example"]})
      expect(result[:errors]).to be_nil
      expect(guests_of(space_reservation))
        .to eq ["quico.avila@enti.example", "nuevo.profe@enti.example", "pere@other.example"]
      expect(guests_of(camera_reservation)).to eq []
    end

    it "saves no guests when there are none" do
      result = query(submit, user.id, {})
      expect(result[:errors]).to be_nil
      expect(guests_of(space_reservation)).to eq []
    end

    it "refuses an email of another domain without a leihs account" do
      result = query(submit, user.id, {guestEmails: ["someone@gmail.example"]})
      expect(result[:errors].map { |e| e[:message] }.join)
        .to include "A guest must have a leihs account or an email of your own domain: someone@gmail.example"
      expect(database[:reservations].where(id: space_reservation.id).get(:status)).to eq "unsubmitted"
    end

    it "refuses the mailbox of the calendars, which organizes the events" do
      result = query(submit, user.id, {guestEmails: ["SO@enti.example"]})
      expect(result[:errors].map { |e| e[:message] }.join)
        .to include "The mailbox of the calendars cannot be a guest: so@enti.example"
    end

    it "refuses something that is not an email" do
      result = query(submit, user.id, {guestEmails: ["quico avila"]})
      expect(result[:errors].map { |e| e[:message] }.join)
        .to include "Not a valid email for a guest: quico avila"
    end

    it "refuses more than 20 guests" do
      emails = (1..21).map { |i| "guest#{i}@enti.example" }
      result = query(submit, user.id, {guestEmails: emails})
      expect(result[:errors].map { |e| e[:message] }.join).to include "At most 20 guests."
    end
  end
end
